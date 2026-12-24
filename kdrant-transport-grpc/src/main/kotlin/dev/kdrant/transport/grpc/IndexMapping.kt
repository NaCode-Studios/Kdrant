@file:Suppress("DEPRECATION") // Legacy `on_disk` stays writable while callers migrate to memory tiers.

package dev.kdrant.transport.grpc

import dev.kdrant.model.PayloadIndexParams
import dev.kdrant.model.SnowballLanguage
import dev.kdrant.model.StemmingAlgorithm
import dev.kdrant.model.StopwordLanguage
import dev.kdrant.model.Stopwords
import dev.kdrant.model.TextScoring
import dev.kdrant.model.Tokenizer
import qdrant.Collections
import qdrant.Points

/** The parameters of a payload index in both directions: what creates one, and what `getCollection` reports. */
internal object IndexMapping {

    /**
     * The index type carried by [params], so the gRPC request names it the way the REST body's
     * `type` discriminator does.
     */
    fun fieldType(params: PayloadIndexParams): Points.FieldType = when (params) {
        is PayloadIndexParams.Keyword -> Points.FieldType.FieldTypeKeyword
        is PayloadIndexParams.Integer -> Points.FieldType.FieldTypeInteger
        is PayloadIndexParams.Float -> Points.FieldType.FieldTypeFloat
        is PayloadIndexParams.Geo -> Points.FieldType.FieldTypeGeo
        is PayloadIndexParams.Text -> Points.FieldType.FieldTypeText
        is PayloadIndexParams.Bool -> Points.FieldType.FieldTypeBool
        is PayloadIndexParams.Datetime -> Points.FieldType.FieldTypeDatetime
        is PayloadIndexParams.Uuid -> Points.FieldType.FieldTypeUuid
    }

    /**
     * The index parameters as the protobuf oneof. Every field is optional on both sides, so an unset
     * Kotlin `null` stays unset here rather than being sent as a default the server would then apply.
     */
    fun toProto(params: PayloadIndexParams): Collections.PayloadIndexParams =
        Collections.PayloadIndexParams.newBuilder().apply {
            when (params) {
                is PayloadIndexParams.Keyword -> keywordIndexParams = keyword(params)
                is PayloadIndexParams.Integer -> integerIndexParams = integer(params)
                is PayloadIndexParams.Float -> floatIndexParams = float(params)
                is PayloadIndexParams.Geo -> geoIndexParams = geo(params)
                is PayloadIndexParams.Text -> textIndexParams = text(params)
                is PayloadIndexParams.Bool -> boolIndexParams = bool(params)
                is PayloadIndexParams.Datetime -> datetimeIndexParams = datetime(params)
                is PayloadIndexParams.Uuid -> uuidIndexParams = uuid(params)
            }
        }.build()

    private fun keyword(params: PayloadIndexParams.Keyword): Collections.KeywordIndexParams =
        Collections.KeywordIndexParams.newBuilder().apply {
            params.isTenant?.let { isTenant = it }
            params.onDisk?.let { onDisk = it }
            // REST spells this as a boolean; gRPC as an empty message whose presence enables it.
            if (params.prefix == true) prefix = Collections.KeywordPrefixParams.newBuilder().build()
            params.memory?.let { memory = RequestMapping.memory(it) }
            params.enableHnsw?.let { enableHnsw = it }
            params.nested?.let { nested = it }
        }.build()

    private fun integer(params: PayloadIndexParams.Integer): Collections.IntegerIndexParams =
        Collections.IntegerIndexParams.newBuilder().apply {
            params.lookup?.let { lookup = it }
            params.range?.let { range = it }
            params.isPrincipal?.let { isPrincipal = it }
            params.onDisk?.let { onDisk = it }
            params.memory?.let { memory = RequestMapping.memory(it) }
            params.enableHnsw?.let { enableHnsw = it }
            params.nested?.let { nested = it }
        }.build()

    private fun float(params: PayloadIndexParams.Float): Collections.FloatIndexParams =
        Collections.FloatIndexParams.newBuilder().apply {
            params.isPrincipal?.let { isPrincipal = it }
            params.onDisk?.let { onDisk = it }
            params.memory?.let { memory = RequestMapping.memory(it) }
            params.enableHnsw?.let { enableHnsw = it }
            params.nested?.let { nested = it }
        }.build()

    private fun geo(params: PayloadIndexParams.Geo): Collections.GeoIndexParams =
        Collections.GeoIndexParams.newBuilder().apply {
            params.onDisk?.let { onDisk = it }
            params.memory?.let { memory = RequestMapping.memory(it) }
            params.enableHnsw?.let { enableHnsw = it }
            params.nested?.let { nested = it }
        }.build()

    private fun text(params: PayloadIndexParams.Text): Collections.TextIndexParams =
        Collections.TextIndexParams.newBuilder().apply {
            // The tokenizer is a plain field rather than an optional one, and its zero value is
            // `Unknown`, which the server rejects. Leaving it unset therefore means asking for the
            // server's own default explicitly.
            tokenizer = tokenizer(params.tokenizer)
            params.lowercase?.let { lowercase = it }
            params.minTokenLen?.let { minTokenLen = it.toLong() }
            params.maxTokenLen?.let { maxTokenLen = it.toLong() }
            params.phraseMatching?.let { phraseMatching = it }
            params.asciiFolding?.let { asciiFolding = it }
            params.stemmer?.let { stemmer = stemmer(it) }
            params.stopwords?.let { stopwords = stopwords(it) }
            params.scoring?.let { scoring = scoring(it) }
            params.onDisk?.let { onDisk = it }
            params.memory?.let { memory = RequestMapping.memory(it) }
            params.enableHnsw?.let { enableHnsw = it }
            params.nested?.let { nested = it }
        }.build()

    private fun bool(params: PayloadIndexParams.Bool): Collections.BoolIndexParams =
        Collections.BoolIndexParams.newBuilder().apply {
            params.onDisk?.let { onDisk = it }
            params.memory?.let { memory = RequestMapping.memory(it) }
            params.enableHnsw?.let { enableHnsw = it }
            params.nested?.let { nested = it }
        }.build()

    private fun datetime(params: PayloadIndexParams.Datetime): Collections.DatetimeIndexParams =
        Collections.DatetimeIndexParams.newBuilder().apply {
            params.isPrincipal?.let { isPrincipal = it }
            params.onDisk?.let { onDisk = it }
            params.memory?.let { memory = RequestMapping.memory(it) }
            params.enableHnsw?.let { enableHnsw = it }
            params.nested?.let { nested = it }
        }.build()

    private fun uuid(params: PayloadIndexParams.Uuid): Collections.UuidIndexParams =
        Collections.UuidIndexParams.newBuilder().apply {
            params.isTenant?.let { isTenant = it }
            params.onDisk?.let { onDisk = it }
            params.memory?.let { memory = RequestMapping.memory(it) }
            params.enableHnsw?.let { enableHnsw = it }
            params.nested?.let { nested = it }
        }.build()

    private fun tokenizer(value: Tokenizer?): Collections.TokenizerType = when (value) {
        null -> Collections.TokenizerType.Word
        Tokenizer.PREFIX -> Collections.TokenizerType.Prefix
        Tokenizer.WHITESPACE -> Collections.TokenizerType.Whitespace
        Tokenizer.WORD -> Collections.TokenizerType.Word
        Tokenizer.MULTILINGUAL -> Collections.TokenizerType.Multilingual
        Tokenizer.CODE -> Collections.TokenizerType.Code
        Tokenizer.UNKNOWN -> RequestMapping.refuseUnknown("Tokenizer")
    }

    /**
     * Qdrant's gRPC shape is a oneof rather than REST's tagged object, so the two spellings differ and the
     * model carries neither: `{"type":"snowball","language":"italian"}` over HTTP, a `snowball` field here.
     */
    private fun stemmer(algorithm: StemmingAlgorithm): Collections.StemmingAlgorithm =
        Collections.StemmingAlgorithm.newBuilder().apply {
            when (algorithm) {
                is StemmingAlgorithm.Snowball -> snowball = Collections.SnowballParams.newBuilder()
                    .setLanguage(algorithm.language.name.lowercase())
                    .build()
                StemmingAlgorithm.Disabled -> disabled = Collections.DisabledStemmer.newBuilder().build()
            }
        }.build()

    /** The parameters an index was built with, or `null` for an index type this client does not know. */
    fun toModel(params: Collections.PayloadIndexParams): PayloadIndexParams? =
        when (params.indexParamsCase) {
            Collections.PayloadIndexParams.IndexParamsCase.KEYWORD_INDEX_PARAMS ->
                keywordToModel(params.keywordIndexParams)
            Collections.PayloadIndexParams.IndexParamsCase.INTEGER_INDEX_PARAMS ->
                integerToModel(params.integerIndexParams)
            Collections.PayloadIndexParams.IndexParamsCase.FLOAT_INDEX_PARAMS ->
                floatToModel(params.floatIndexParams)
            Collections.PayloadIndexParams.IndexParamsCase.GEO_INDEX_PARAMS ->
                geoToModel(params.geoIndexParams)
            Collections.PayloadIndexParams.IndexParamsCase.TEXT_INDEX_PARAMS ->
                textToModel(params.textIndexParams)
            Collections.PayloadIndexParams.IndexParamsCase.BOOL_INDEX_PARAMS ->
                boolToModel(params.boolIndexParams)
            Collections.PayloadIndexParams.IndexParamsCase.DATETIME_INDEX_PARAMS ->
                datetimeToModel(params.datetimeIndexParams)
            Collections.PayloadIndexParams.IndexParamsCase.UUID_INDEX_PARAMS ->
                uuidToModel(params.uuidIndexParams)
            Collections.PayloadIndexParams.IndexParamsCase.INDEXPARAMS_NOT_SET, null -> null
        }

    private fun keywordToModel(params: Collections.KeywordIndexParams) = PayloadIndexParams.Keyword(
        isTenant = params.takeIf { it.hasIsTenant() }?.isTenant,
        // An empty message whose presence enables it, where REST has a boolean.
        prefix = if (params.hasPrefix()) true else null,
        onDisk = params.takeIf { it.hasOnDisk() }?.onDisk,
        memory = params.takeIf { it.hasMemory() }?.memory?.let(SettingsMapping::memoryToModel),
        enableHnsw = params.takeIf { it.hasEnableHnsw() }?.enableHnsw,
        nested = params.takeIf { it.hasNested() }?.nested,
    )

    private fun integerToModel(params: Collections.IntegerIndexParams) = PayloadIndexParams.Integer(
        lookup = params.takeIf { it.hasLookup() }?.lookup,
        range = params.takeIf { it.hasRange() }?.range,
        isPrincipal = params.takeIf { it.hasIsPrincipal() }?.isPrincipal,
        onDisk = params.takeIf { it.hasOnDisk() }?.onDisk,
        memory = params.takeIf { it.hasMemory() }?.memory?.let(SettingsMapping::memoryToModel),
        enableHnsw = params.takeIf { it.hasEnableHnsw() }?.enableHnsw,
        nested = params.takeIf { it.hasNested() }?.nested,
    )

    private fun floatToModel(params: Collections.FloatIndexParams) = PayloadIndexParams.Float(
        isPrincipal = params.takeIf { it.hasIsPrincipal() }?.isPrincipal,
        onDisk = params.takeIf { it.hasOnDisk() }?.onDisk,
        memory = params.takeIf { it.hasMemory() }?.memory?.let(SettingsMapping::memoryToModel),
        enableHnsw = params.takeIf { it.hasEnableHnsw() }?.enableHnsw,
        nested = params.takeIf { it.hasNested() }?.nested,
    )

    private fun geoToModel(params: Collections.GeoIndexParams) = PayloadIndexParams.Geo(
        onDisk = params.takeIf { it.hasOnDisk() }?.onDisk,
        memory = params.takeIf { it.hasMemory() }?.memory?.let(SettingsMapping::memoryToModel),
        enableHnsw = params.takeIf { it.hasEnableHnsw() }?.enableHnsw,
        nested = params.takeIf { it.hasNested() }?.nested,
    )

    private fun textToModel(params: Collections.TextIndexParams) = PayloadIndexParams.Text(
        tokenizer = tokenizerToModel(params.tokenizer),
        minTokenLen = params.takeIf { it.hasMinTokenLen() }?.let { SettingsMapping.saturated(it.minTokenLen) },
        maxTokenLen = params.takeIf { it.hasMaxTokenLen() }?.let { SettingsMapping.saturated(it.maxTokenLen) },
        lowercase = params.takeIf { it.hasLowercase() }?.lowercase,
        phraseMatching = params.takeIf { it.hasPhraseMatching() }?.phraseMatching,
        asciiFolding = params.takeIf { it.hasAsciiFolding() }?.asciiFolding,
        stemmer = params.takeIf { it.hasStemmer() }?.stemmer?.let(::stemmerToModel),
        stopwords = params.takeIf { it.hasStopwords() }?.stopwords?.let(::stopwordsToModel),
        scoring = params.takeIf { it.hasScoring() }?.scoring?.let(::scoringToModel),
        onDisk = params.takeIf { it.hasOnDisk() }?.onDisk,
        memory = params.takeIf { it.hasMemory() }?.memory?.let(SettingsMapping::memoryToModel),
        enableHnsw = params.takeIf { it.hasEnableHnsw() }?.enableHnsw,
        nested = params.takeIf { it.hasNested() }?.nested,
    )

    private fun boolToModel(params: Collections.BoolIndexParams) = PayloadIndexParams.Bool(
        onDisk = params.takeIf { it.hasOnDisk() }?.onDisk,
        memory = params.takeIf { it.hasMemory() }?.memory?.let(SettingsMapping::memoryToModel),
        enableHnsw = params.takeIf { it.hasEnableHnsw() }?.enableHnsw,
        nested = params.takeIf { it.hasNested() }?.nested,
    )

    private fun datetimeToModel(params: Collections.DatetimeIndexParams) = PayloadIndexParams.Datetime(
        isPrincipal = params.takeIf { it.hasIsPrincipal() }?.isPrincipal,
        onDisk = params.takeIf { it.hasOnDisk() }?.onDisk,
        memory = params.takeIf { it.hasMemory() }?.memory?.let(SettingsMapping::memoryToModel),
        enableHnsw = params.takeIf { it.hasEnableHnsw() }?.enableHnsw,
        nested = params.takeIf { it.hasNested() }?.nested,
    )

    private fun uuidToModel(params: Collections.UuidIndexParams) = PayloadIndexParams.Uuid(
        isTenant = params.takeIf { it.hasIsTenant() }?.isTenant,
        onDisk = params.takeIf { it.hasOnDisk() }?.onDisk,
        memory = params.takeIf { it.hasMemory() }?.memory?.let(SettingsMapping::memoryToModel),
        enableHnsw = params.takeIf { it.hasEnableHnsw() }?.enableHnsw,
        nested = params.takeIf { it.hasNested() }?.nested,
    )

    private fun tokenizerToModel(value: Collections.TokenizerType): Tokenizer = when (value) {
        Collections.TokenizerType.Prefix -> Tokenizer.PREFIX
        Collections.TokenizerType.Whitespace -> Tokenizer.WHITESPACE
        Collections.TokenizerType.Word -> Tokenizer.WORD
        Collections.TokenizerType.Multilingual -> Tokenizer.MULTILINGUAL
        Collections.TokenizerType.Code -> Tokenizer.CODE
        else -> Tokenizer.UNKNOWN
    }

    private fun stemmerToModel(algorithm: Collections.StemmingAlgorithm): StemmingAlgorithm? =
        when (algorithm.stemmingParamsCase) {
            Collections.StemmingAlgorithm.StemmingParamsCase.SNOWBALL ->
                SnowballLanguage.entries.firstOrNull { it.name.equals(algorithm.snowball.language, ignoreCase = true) }
                    ?.let(StemmingAlgorithm::Snowball)
            Collections.StemmingAlgorithm.StemmingParamsCase.DISABLED -> StemmingAlgorithm.Disabled
            Collections.StemmingAlgorithm.StemmingParamsCase.STEMMINGPARAMS_NOT_SET, null -> null
        }

    private fun stopwords(stopwords: Stopwords): Collections.StopwordsSet =
        Collections.StopwordsSet.newBuilder()
            .addAllLanguages(stopwords.languages.map { it.name.lowercase() })
            .addAllCustom(stopwords.custom)
            .build()

    /** `null` when a language is not one this client can name, as the REST engine reads it. */
    private fun stopwordsToModel(set: Collections.StopwordsSet): Stopwords? {
        val languages = set.languagesList.map { name ->
            StopwordLanguage.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return null
        }
        if (languages.isEmpty() && set.customList.isEmpty()) return null
        return Stopwords(languages, set.customList.toList())
    }

    private fun scoring(scoring: TextScoring): Collections.TextScoringParams =
        Collections.TextScoringParams.newBuilder()
            .setType(
                when (scoring) {
                    TextScoring.BM25 -> Collections.TextScoringType.Bm25
                    TextScoring.UNKNOWN -> RequestMapping.refuseUnknown("TextScoring")
                },
            )
            .build()

    private fun scoringToModel(params: Collections.TextScoringParams): TextScoring = when (params.type) {
        Collections.TextScoringType.Bm25 -> TextScoring.BM25
        else -> TextScoring.UNKNOWN
    }
}
