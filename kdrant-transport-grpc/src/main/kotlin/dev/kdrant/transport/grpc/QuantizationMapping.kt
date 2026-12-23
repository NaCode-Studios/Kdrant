@file:Suppress("DEPRECATION") // Qdrant 1.19 marks legacy fields deprecated; Kdrant keeps them source-compatible.

package dev.kdrant.transport.grpc

import dev.kdrant.model.BinaryQuantizationEncoding
import dev.kdrant.model.BinaryQuantizationQueryEncoding
import dev.kdrant.model.CompressionRatio
import dev.kdrant.model.QuantizationConfig
import dev.kdrant.model.TurboQuantBitSize
import qdrant.Collections

/**
 * Quantization in both directions. A create sends a `QuantizationConfig` and an update a
 * `QuantizationConfigDiff`, which is the same thing with one more case, the one that removes it.
 */
internal object QuantizationMapping {

    fun toProto(config: QuantizationConfig): Collections.QuantizationConfig =
        Collections.QuantizationConfig.newBuilder().apply {
            when (config) {
                is QuantizationConfig.Scalar -> scalar = scalar(config)
                is QuantizationConfig.Binary -> binary = binary(config)
                is QuantizationConfig.Product -> product = product(config)
                is QuantizationConfig.Turbo -> turboquant = turbo(config)
                QuantizationConfig.Disabled -> throw IllegalArgumentException(
                    "QuantizationConfig.Disabled removes quantization in an update; a new collection or " +
                        "vector has none until it is given one, so leave the setting out",
                )
            }
        }.build()

    fun toDiff(config: QuantizationConfig): Collections.QuantizationConfigDiff =
        Collections.QuantizationConfigDiff.newBuilder().apply {
            when (config) {
                is QuantizationConfig.Scalar -> scalar = scalar(config)
                is QuantizationConfig.Binary -> binary = binary(config)
                is QuantizationConfig.Product -> product = product(config)
                is QuantizationConfig.Turbo -> turboquant = turbo(config)
                QuantizationConfig.Disabled -> disabled = Collections.Disabled.getDefaultInstance()
            }
        }.build()

    /** `null` for a family a newer Qdrant added, as the REST engine reads it. */
    fun toModel(config: Collections.QuantizationConfig): QuantizationConfig? = when (config.quantizationCase) {
        Collections.QuantizationConfig.QuantizationCase.SCALAR -> config.scalar.let { scalar ->
            QuantizationConfig.Scalar(
                quantile = scalar.takeIf { it.hasQuantile() }?.quantile,
                alwaysRam = scalar.takeIf { it.hasAlwaysRam() }?.alwaysRam,
                memory = scalar.takeIf { it.hasMemory() }?.memory?.let(SettingsMapping::memoryToModel),
            )
        }
        Collections.QuantizationConfig.QuantizationCase.BINARY -> config.binary.let { binary ->
            QuantizationConfig.Binary(
                alwaysRam = binary.takeIf { it.hasAlwaysRam() }?.alwaysRam,
                memory = binary.takeIf { it.hasMemory() }?.memory?.let(SettingsMapping::memoryToModel),
                encoding = binary.takeIf { it.hasEncoding() }?.encoding?.let(::encodingToModel),
                queryEncoding = binary.takeIf { it.hasQueryEncoding() }?.queryEncoding?.let(::queryEncodingToModel),
            )
        }
        Collections.QuantizationConfig.QuantizationCase.PRODUCT -> config.product.let { product ->
            QuantizationConfig.Product(
                compression = compressionToModel(product.compression),
                alwaysRam = product.takeIf { it.hasAlwaysRam() }?.alwaysRam,
                memory = product.takeIf { it.hasMemory() }?.memory?.let(SettingsMapping::memoryToModel),
            )
        }
        Collections.QuantizationConfig.QuantizationCase.TURBOQUANT -> config.turboquant.let { turbo ->
            QuantizationConfig.Turbo(
                bits = turbo.takeIf { it.hasBits() }?.bits?.let(::bitsToModel),
                alwaysRam = turbo.takeIf { it.hasAlwaysRam() }?.alwaysRam,
                memory = turbo.takeIf { it.hasMemory() }?.memory?.let(SettingsMapping::memoryToModel),
            )
        }
        Collections.QuantizationConfig.QuantizationCase.QUANTIZATION_NOT_SET, null -> null
    }

    private fun scalar(config: QuantizationConfig.Scalar): Collections.ScalarQuantization =
        Collections.ScalarQuantization.newBuilder().apply {
            // The model has one scalar type, the same `int8` the REST serializer writes.
            type = Collections.QuantizationType.Int8
            config.quantile?.let { quantile = it }
            config.alwaysRam?.let { alwaysRam = it }
            config.memory?.let { memory = RequestMapping.memory(it) }
        }.build()

    private fun binary(config: QuantizationConfig.Binary): Collections.BinaryQuantization =
        Collections.BinaryQuantization.newBuilder().apply {
            config.alwaysRam?.let { alwaysRam = it }
            config.memory?.let { memory = RequestMapping.memory(it) }
            config.encoding?.let { encoding = encoding(it) }
            config.queryEncoding?.let {
                queryEncoding = Collections.BinaryQuantizationQueryEncoding.newBuilder()
                    .setSetting(queryEncoding(it))
                    .build()
            }
        }.build()

    private fun encoding(encoding: BinaryQuantizationEncoding): Collections.BinaryQuantizationEncoding =
        when (encoding) {
            BinaryQuantizationEncoding.ONE_BIT -> Collections.BinaryQuantizationEncoding.OneBit
            BinaryQuantizationEncoding.TWO_BITS -> Collections.BinaryQuantizationEncoding.TwoBits
            BinaryQuantizationEncoding.ONE_AND_HALF_BITS -> Collections.BinaryQuantizationEncoding.OneAndHalfBits
            BinaryQuantizationEncoding.UNKNOWN -> RequestMapping.refuseUnknown("BinaryQuantizationEncoding")
        }

    private fun encodingToModel(encoding: Collections.BinaryQuantizationEncoding): BinaryQuantizationEncoding =
        when (encoding) {
            Collections.BinaryQuantizationEncoding.OneBit -> BinaryQuantizationEncoding.ONE_BIT
            Collections.BinaryQuantizationEncoding.TwoBits -> BinaryQuantizationEncoding.TWO_BITS
            Collections.BinaryQuantizationEncoding.OneAndHalfBits -> BinaryQuantizationEncoding.ONE_AND_HALF_BITS
            else -> BinaryQuantizationEncoding.UNKNOWN
        }

    private fun queryEncoding(
        encoding: BinaryQuantizationQueryEncoding,
    ): Collections.BinaryQuantizationQueryEncoding.Setting = when (encoding) {
        BinaryQuantizationQueryEncoding.DEFAULT -> Collections.BinaryQuantizationQueryEncoding.Setting.Default
        BinaryQuantizationQueryEncoding.BINARY -> Collections.BinaryQuantizationQueryEncoding.Setting.Binary
        BinaryQuantizationQueryEncoding.SCALAR_4_BITS ->
            Collections.BinaryQuantizationQueryEncoding.Setting.Scalar4Bits
        BinaryQuantizationQueryEncoding.SCALAR_8_BITS ->
            Collections.BinaryQuantizationQueryEncoding.Setting.Scalar8Bits
        BinaryQuantizationQueryEncoding.UNKNOWN ->
            RequestMapping.refuseUnknown("BinaryQuantizationQueryEncoding")
    }

    private fun queryEncodingToModel(
        encoding: Collections.BinaryQuantizationQueryEncoding,
    ): BinaryQuantizationQueryEncoding? {
        if (!encoding.hasSetting()) return null
        return when (encoding.setting) {
            Collections.BinaryQuantizationQueryEncoding.Setting.Default -> BinaryQuantizationQueryEncoding.DEFAULT
            Collections.BinaryQuantizationQueryEncoding.Setting.Binary -> BinaryQuantizationQueryEncoding.BINARY
            Collections.BinaryQuantizationQueryEncoding.Setting.Scalar4Bits ->
                BinaryQuantizationQueryEncoding.SCALAR_4_BITS
            Collections.BinaryQuantizationQueryEncoding.Setting.Scalar8Bits ->
                BinaryQuantizationQueryEncoding.SCALAR_8_BITS
            else -> BinaryQuantizationQueryEncoding.UNKNOWN
        }
    }

    private fun product(config: QuantizationConfig.Product): Collections.ProductQuantization =
        Collections.ProductQuantization.newBuilder().apply {
            compression = when (config.compression) {
                CompressionRatio.X4 -> Collections.CompressionRatio.x4
                CompressionRatio.X8 -> Collections.CompressionRatio.x8
                CompressionRatio.X16 -> Collections.CompressionRatio.x16
                CompressionRatio.X32 -> Collections.CompressionRatio.x32
                CompressionRatio.X64 -> Collections.CompressionRatio.x64
                CompressionRatio.UNKNOWN -> RequestMapping.refuseUnknown("CompressionRatio")
            }
            config.alwaysRam?.let { alwaysRam = it }
            config.memory?.let { memory = RequestMapping.memory(it) }
        }.build()

    private fun compressionToModel(ratio: Collections.CompressionRatio): CompressionRatio = when (ratio) {
        Collections.CompressionRatio.x4 -> CompressionRatio.X4
        Collections.CompressionRatio.x8 -> CompressionRatio.X8
        Collections.CompressionRatio.x16 -> CompressionRatio.X16
        Collections.CompressionRatio.x32 -> CompressionRatio.X32
        Collections.CompressionRatio.x64 -> CompressionRatio.X64
        else -> CompressionRatio.UNKNOWN
    }

    private fun turbo(config: QuantizationConfig.Turbo): Collections.TurboQuantization =
        Collections.TurboQuantization.newBuilder().apply {
            config.bits?.let {
                bits = when (it) {
                    TurboQuantBitSize.BITS_1 -> Collections.TurboQuantBitSize.Bits1
                    TurboQuantBitSize.BITS_1_5 -> Collections.TurboQuantBitSize.Bits1_5
                    TurboQuantBitSize.BITS_2 -> Collections.TurboQuantBitSize.Bits2
                    TurboQuantBitSize.BITS_4 -> Collections.TurboQuantBitSize.Bits4
                    TurboQuantBitSize.BITS_8 -> Collections.TurboQuantBitSize.Bits8
                    TurboQuantBitSize.UNKNOWN -> RequestMapping.refuseUnknown("TurboQuantBitSize")
                }
            }
            config.alwaysRam?.let { alwaysRam = it }
            config.memory?.let { memory = RequestMapping.memory(it) }
        }.build()

    private fun bitsToModel(bits: Collections.TurboQuantBitSize): TurboQuantBitSize = when (bits) {
        Collections.TurboQuantBitSize.Bits1 -> TurboQuantBitSize.BITS_1
        Collections.TurboQuantBitSize.Bits1_5 -> TurboQuantBitSize.BITS_1_5
        Collections.TurboQuantBitSize.Bits2 -> TurboQuantBitSize.BITS_2
        Collections.TurboQuantBitSize.Bits4 -> TurboQuantBitSize.BITS_4
        Collections.TurboQuantBitSize.Bits8 -> TurboQuantBitSize.BITS_8
        else -> TurboQuantBitSize.UNKNOWN
    }
}
