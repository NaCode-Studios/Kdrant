package dev.kdrant.payload

import dev.kdrant.QdrantClient
import dev.kdrant.dsl.FilterBuilder
import dev.kdrant.dsl.ScrollBuilder
import dev.kdrant.dsl.SearchBuilder
import dev.kdrant.model.DeleteSelector
import dev.kdrant.model.Direction
import dev.kdrant.model.FacetHit
import dev.kdrant.model.PointGroup
import dev.kdrant.model.WithLookup
import dev.kdrant.model.WithPayload
import kotlin.time.Instant

/** Creates every index [keys] declares. Qdrant leaves alone the ones that are already there. */
public suspend fun QdrantClient.createPayloadIndexes(name: String, keys: PayloadKeys, wait: Boolean = false) {
    keys.indexes().forEach { (path, index) -> createPayloadIndex(name, path, index, wait) }
}

/** [QdrantClient.facet] by a typed key. */
public suspend fun QdrantClient.facet(
    name: String,
    key: PayloadKey,
    limit: Int? = null,
    exact: Boolean = false,
    filter: FilterBuilder.() -> Unit = {},
): List<FacetHit> = facet(name, key.path, limit, exact, filter)

/** [QdrantClient.searchGroups] by a typed key. */
public suspend fun QdrantClient.searchGroups(
    name: String,
    groupBy: PayloadKey,
    groupSize: Int? = null,
    limit: Int? = null,
    withLookup: WithLookup? = null,
    configure: SearchBuilder.() -> Unit,
): List<PointGroup> = searchGroups(name, groupBy.path, groupSize, limit, withLookup, configure)

/** [QdrantClient.deletePayload] by typed keys. */
public suspend fun QdrantClient.deletePayload(
    name: String,
    selector: DeleteSelector,
    vararg keys: PayloadKey,
    wait: Boolean = false,
): Unit = deletePayload(name, keys.map { it.path }, selector, wait)

/** Orders a search by a number. */
public fun SearchBuilder.orderBy(key: RangeKey, direction: Direction? = null): Unit = orderBy(key.path, direction)

/** Orders a search by a date and time. */
public fun SearchBuilder.orderBy(key: DatetimeKey, direction: Direction? = null): Unit = orderBy(key.path, direction)

/** Orders a scroll by a number. See [ScrollBuilder.orderBy] for [startFrom]. */
public fun ScrollBuilder.orderBy(key: RangeKey, direction: Direction? = null, startFrom: Number? = null): Unit =
    orderBy(key.path, direction, startFrom)

/** Orders a scroll by a date and time. See [ScrollBuilder.orderBy] for [startFrom]. */
public fun ScrollBuilder.orderBy(key: DatetimeKey, direction: Direction? = null, startFrom: Instant? = null): Unit =
    orderByDatetime(key.path, direction, startFrom?.toString())

/** Returns these keys of the payload and no others. */
public fun WithPayload.Companion.include(
    vararg keys: PayloadKey,
): WithPayload = WithPayload.Include(keys.map { it.path })

/** Returns the payload without these keys. */
public fun WithPayload.Companion.exclude(
    vararg keys: PayloadKey,
): WithPayload = WithPayload.Exclude(keys.map { it.path })
