package dev.kdrant.example.typed

import dev.kdrant.QdrantClient
import dev.kdrant.kdrantJson
import dev.kdrant.model.Distance
import dev.kdrant.model.WithPayload
import dev.kdrant.payload.IndexType
import dev.kdrant.payload.Indexed
import dev.kdrant.payload.TypedPayload
import dev.kdrant.payload.createPayloadIndexes
import dev.kdrant.searchAs
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonObject
import kotlin.time.Instant

/** What a point of the collection carries. `ArticleKeys` is generated from it. */
@Serializable
@TypedPayload
data class Article(
    val title: String,
    @Indexed(tenant = true) val customer: String,
    @Indexed @SerialName("published_at") val publishedAt: Instant,
    @Indexed val status: Status,
    @Indexed(type = IndexType.TEXT) val body: String,
    val authors: List<Author>,
)

@Serializable
enum class Status {
    @SerialName("draft")
    DRAFT,

    @SerialName("live")
    LIVE,
}

@Serializable
@TypedPayload
data class Author(@Indexed val name: String, val country: String)

class Articles(private val qdrant: QdrantClient, private val collection: String = "articles") {

    suspend fun prepare() {
        qdrant.createCollection(collection) { vector { size = 2; distance = Distance.COSINE } }
        qdrant.createPayloadIndexes(collection, ArticleKeys, wait = true)
    }

    suspend fun add(id: Long, article: Article, embedding: List<Float>) {
        qdrant.upsert(collection, wait = true) {
            point(id) {
                vector(embedding)
                payload(kdrantJson.encodeToJsonElement(Article.serializer(), article).jsonObject)
            }
        }
    }

    /** What [customer] has published since [since], with somebody of that [name] and [country] among its authors. */
    suspend fun by(name: String, country: String, customer: String, since: Instant, embedding: List<Float>) =
        qdrant.searchAs<Article>(collection) {
            query(embedding)
            withPayload = WithPayload.All
            filter {
                must {
                    ArticleKeys.customer eq customer
                    ArticleKeys.status eq Status.LIVE
                    ArticleKeys.publishedAt gte since
                    // One author who meets both, and not one for each.
                    nested(ArticleKeys.authors) {
                        must {
                            AuthorKeys.name eq name
                            AuthorKeys.country eq country
                        }
                    }
                }
            }
        }
}
