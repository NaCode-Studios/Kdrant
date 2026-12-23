package dev.kdrant.example.java;

import dev.kdrant.QdrantClient;
import dev.kdrant.model.Distance;
import dev.kdrant.model.Record;
import dev.kdrant.model.ScoredPoint;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.jvm.functions.Function1;
import kotlinx.coroutines.BuildersKt;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.CoroutineStart;
import kotlinx.coroutines.GlobalScope;
import kotlinx.coroutines.flow.FlowKt;
import kotlinx.coroutines.future.FutureKt;

/**
 * A collection of articles, used from Java.
 *
 * <p>{@link #future} and {@link #await} are the two bridges, and everything else goes through one of them.
 */
public final class Articles {

    private final QdrantClient qdrant;
    private final String collection;

    public Articles(QdrantClient qdrant, String collection) {
        this.qdrant = qdrant;
        this.collection = collection;
    }

    // --- The two bridges --------------------------------------------------------------------------

    /** A call to a suspend function, which to Java is one more parameter and an {@code Object} back. */
    @FunctionalInterface
    public interface Call<T> {
        Object with(Continuation<? super T> continuation);
    }

    /** Starts the call and returns at once. Cancelling the future cancels the request. */
    public static <T> CompletableFuture<T> future(CoroutineScope scope, Call<T> call) {
        return FutureKt.future(
                scope, EmptyCoroutineContext.INSTANCE, CoroutineStart.DEFAULT, (s, next) -> call.with(next));
    }

    /** Blocks this thread until the call has answered. */
    public static <T> T await(Call<T> call) throws InterruptedException {
        return BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, (s, next) -> call.with(next));
    }

    // --- What the client does ---------------------------------------------------------------------

    public void create() throws InterruptedException {
        Articles.<Unit>await(next -> qdrant.createCollection(collection, block(c -> c.vector(block(v -> {
            v.setSize(2L);
            v.setDistance(Distance.COSINE);
        }))), next));
    }

    public CompletableFuture<?> add(long id, String title, int year, float... embedding) {
        return future(GlobalScope.INSTANCE, next -> qdrant.upsert(collection, true, block(points ->
                points.point(id, block(point -> {
                    point.vector(embedding);
                    point.payload(block(payload -> {
                        payload.put("title", title);
                        payload.put("year", year);
                    }));
                }))), next));
    }

    public CompletableFuture<List<ScoredPoint>> since(int year, float... embedding) {
        return future(GlobalScope.INSTANCE, next -> qdrant.search(collection, block(search -> {
            search.query(embedding);
            search.setLimit(10);
            search.filter(block(filter -> filter.must(block(must -> must.gte("year", year)))));
        }), next));
    }

    /** A scroll is a {@code Flow}, which suspends when it is collected and not when it is made. */
    public List<Record> all() throws InterruptedException {
        return Articles.<List<? extends Record>>await(next ->
                FlowKt.toList(qdrant.scroll(collection, 100, block(scroll -> {})), new ArrayList<>(), next))
                .stream().<Record>map(record -> record).toList();
    }

    public void drop() throws InterruptedException {
        Articles.<Unit>await(next -> qdrant.deleteCollection(collection, next));
    }

    /** A builder block, which Kotlin wants to return {@code Unit}. */
    private static <B> Function1<B, Unit> block(java.util.function.Consumer<? super B> body) {
        return builder -> {
            body.accept(builder);
            return Unit.INSTANCE;
        };
    }
}
