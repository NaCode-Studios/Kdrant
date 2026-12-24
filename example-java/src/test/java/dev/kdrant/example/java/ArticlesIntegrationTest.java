package dev.kdrant.example.java;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.kdrant.QdrantClient;
import dev.kdrant.KdrantException;
import dev.kdrant.inmemory.InMemoryQdrantTransportKt;
import dev.kdrant.model.PointId;
import dev.kdrant.testkit.QdrantServer;
import dev.kdrant.transport.rest.KdrantJava;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;

/** Java against a real Qdrant, and the same Java against the client that needs none. */
class ArticlesIntegrationTest {

    @Test
    void aRealQdrant() throws Exception {
        try (QdrantServer server = QdrantServer.Companion.startOrSkip(QdrantServer.Companion.getImage(), Map.of());
                QdrantClient qdrant = KdrantJava.connect(
                        server.getHost(), server.getRestPort(), config -> config.setMaxRetries(1))) {
            storesFindsAndLists(qdrant);
        }
    }

    @Test
    void noQdrantAtAll() throws Exception {
        try (QdrantClient qdrant = InMemoryQdrantTransportKt.KdrantInMemory()) {
            storesFindsAndLists(qdrant);
        }
    }

    private static void storesFindsAndLists(QdrantClient qdrant) throws Exception {
        Articles articles = new Articles(qdrant, "articles");
        articles.create();
        CompletableFuture.allOf(
                articles.add(1, "Old", 2019, 1f, 0f),
                articles.add(2, "Near", 2025, 1f, 0.1f),
                articles.add(3, "Far", 2026, 0f, 1f)).get();

        List<PointId> found = articles.since(2020, 1f, 0f).get().stream().map(point -> point.getId()).toList();
        assertEquals(List.of(PointId.Companion.num(2), PointId.Companion.num(3)), found);
        assertEquals(3, articles.all().size());

        articles.drop();
        // What Kotlin catches as a KdrantException arrives as the cause of the future's own exception.
        ExecutionException failure = assertThrows(ExecutionException.class, () -> articles.since(2020, 1f, 0f).get());
        assertInstanceOf(KdrantException.CollectionNotFound.class, failure.getCause());
        // And out of runBlocking as itself, unchecked, so nothing makes Java declare it.
        assertThrows(KdrantException.CollectionNotFound.class, articles::all);
    }
}
