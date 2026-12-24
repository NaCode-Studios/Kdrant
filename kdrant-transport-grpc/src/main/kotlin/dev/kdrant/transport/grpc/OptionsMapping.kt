package dev.kdrant.transport.grpc

import dev.kdrant.model.ReadConsistency
import dev.kdrant.model.RequestOptions
import dev.kdrant.model.ShardKeySelector
import dev.kdrant.model.UpdateMode
import dev.kdrant.model.WriteOrdering
import qdrant.Points

/**
 * [RequestOptions] in wire form, worked out once per transport rather than once per call. A `null` is an
 * option nobody set, and its field stays off the request.
 */
internal class WireOptions(options: RequestOptions) {
    val seconds: Long? = options.timeoutSeconds?.toLong()
    val consistency: Points.ReadConsistency? = options.consistency?.let(OptionsMapping::consistency)
    val ordering: Points.WriteOrdering? = options.ordering?.let(OptionsMapping::ordering)
    val shardKeys: Points.ShardKeySelector? = options.shardKey?.let(OptionsMapping::shardKeys)
}

internal object OptionsMapping {

    fun consistency(consistency: ReadConsistency): Points.ReadConsistency =
        Points.ReadConsistency.newBuilder().apply {
            when (consistency) {
                is ReadConsistency.Factor -> factor = consistency.replicas.toLong()
                ReadConsistency.Majority -> type = Points.ReadConsistencyType.Majority
                ReadConsistency.Quorum -> type = Points.ReadConsistencyType.Quorum
                ReadConsistency.All -> type = Points.ReadConsistencyType.All
            }
        }.build()

    fun ordering(ordering: WriteOrdering): Points.WriteOrdering = Points.WriteOrdering.newBuilder().apply {
        type = when (ordering) {
            WriteOrdering.WEAK -> Points.WriteOrderingType.Weak
            WriteOrdering.MEDIUM -> Points.WriteOrderingType.Medium
            WriteOrdering.STRONG -> Points.WriteOrderingType.Strong
        }
    }.build()

    fun shardKeys(selector: ShardKeySelector): Points.ShardKeySelector =
        Points.ShardKeySelector.newBuilder().apply {
            when (selector) {
                is ShardKeySelector.Keys -> addAllShardKeys(selector.keys.map(RequestMapping::shardKey))
                is ShardKeySelector.WithFallback -> {
                    addShardKeys(RequestMapping.shardKey(selector.target))
                    fallback = RequestMapping.shardKey(selector.fallback)
                }
            }
        }.build()

    fun updateMode(mode: UpdateMode): Points.UpdateMode = when (mode) {
        UpdateMode.UPSERT -> Points.UpdateMode.Upsert
        UpdateMode.INSERT_ONLY -> Points.UpdateMode.InsertOnly
        UpdateMode.UPDATE_ONLY -> Points.UpdateMode.UpdateOnly
    }
}
