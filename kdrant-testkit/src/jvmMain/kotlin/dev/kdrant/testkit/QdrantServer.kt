package dev.kdrant.testkit

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.testcontainers.DockerClientFactory
import org.testcontainers.qdrant.QdrantContainer
import java.io.Closeable
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * One running Qdrant, however this machine can run it.
 *
 * In CI that is a container. On a machine without Docker it is the static binary Qdrant publishes for
 * every release, started on free ports over a temporary directory. The tests do not know which one they
 * were given, which is the point: a suite that can only run in CI finds its first failure in CI.
 *
 * Set `KDRANT_QDRANT_HOME` to a directory laid out as `<tag>/qdrant`, for example `v1.21.0/qdrant`, to
 * use binaries. A binary wins over Docker when both are there, because whoever set the variable asked
 * for it.
 */
public interface QdrantServer : Closeable {
    /** Where the server listens, as reachable from the test process. */
    public val host: String

    /** The REST port, as reachable from the test process. */
    public val restPort: Int

    /** The gRPC port, as reachable from the test process. */
    public val grpcPort: Int

    public companion object {
        /** The server every suite runs against unless `QDRANT_IMAGE` says otherwise. */
        public const val DEFAULT_IMAGE: String = "qdrant/qdrant:v1.21.0"

        /** `QDRANT_IMAGE` when it is set, [DEFAULT_IMAGE] when it is not. */
        public val image: String get() = System.getenv("QDRANT_IMAGE") ?: DEFAULT_IMAGE

        /**
         * Starts a server, or skips the calling test when this machine has no way to run one.
         *
         * [environment] is Qdrant's own configuration, spelled as the variables it reads
         * (`QDRANT__SERVICE__API_KEY`), so it means the same to a container and to a process.
         */
        public fun startOrSkip(
            image: String = this.image,
            environment: Map<String, String> = emptyMap(),
        ): QdrantServer {
            val binary = QdrantBinary.find(image)
            if (binary != null) return QdrantProcess(binary, environment).start()
            assumeTrue(
                DockerClientFactory.instance().isDockerAvailable,
                "Neither Docker nor a Qdrant binary for $image is available; skipping",
            )
            return ContainerServer(
                QdrantContainer(image).also { container ->
                    environment.forEach { (name, value) -> container.withEnv(name, value) }
                    container.start()
                },
            )
        }
    }
}

private class ContainerServer(private val container: QdrantContainer) : QdrantServer {
    override val host: String get() = container.host
    override val restPort: Int get() = container.getMappedPort(REST_PORT)
    override val grpcPort: Int get() = container.grpcPort

    override fun close() {
        if (container.isRunning) container.close()
    }

    private companion object {
        const val REST_PORT = 6333
    }
}

/** Finds the binary that stands in for a container image. */
internal object QdrantBinary {
    /** The binary for the tag [image] names, or null when `KDRANT_QDRANT_HOME` does not hold one. */
    fun find(image: String): File? {
        val home = System.getenv("KDRANT_QDRANT_HOME")?.takeIf(String::isNotBlank) ?: return null
        return File(home, image.substringAfterLast(':')).resolve("qdrant").takeIf { it.canExecute() }
    }
}

/**
 * A Qdrant process on loopback, with its storage in a temporary directory that goes away with it.
 *
 * [arguments] is the command line, which only a cluster needs. The ports are chosen by the operating
 * system rather than fixed, so two suites can run at once.
 */
internal class QdrantProcess(
    private val binary: File,
    private val environment: Map<String, String> = emptyMap(),
    private val arguments: List<String> = emptyList(),
) : QdrantServer {
    override val host: String = "127.0.0.1"
    override val restPort: Int = freePort()
    override val grpcPort: Int = freePort()

    private val directory: File = Files.createTempDirectory("kdrant-qdrant").toFile()
    private val log: File = directory.resolve("qdrant.log")
    private var process: Process? = null

    val isRunning: Boolean get() = process?.isAlive == true

    fun start(): QdrantProcess {
        val builder = ProcessBuilder(listOf(binary.absolutePath, "--disable-telemetry") + arguments)
            .directory(directory)
            .redirectErrorStream(true)
            .redirectOutput(log)
        builder.environment().apply {
            put("QDRANT__SERVICE__HOST", host)
            put("QDRANT__SERVICE__HTTP_PORT", restPort.toString())
            put("QDRANT__SERVICE__GRPC_PORT", grpcPort.toString())
            put("QDRANT__STORAGE__STORAGE_PATH", directory.resolve("storage").path)
            put("QDRANT__STORAGE__SNAPSHOTS_PATH", directory.resolve("snapshots").path)
            putAll(environment)
        }
        process = builder.start()
        awaitReady()
        return this
    }

    /** Stops the process and leaves its storage, which is what a node that went away looks like. */
    fun stop() {
        val running = process ?: return
        running.destroy()
        if (!running.waitFor(STOP_SECONDS, TimeUnit.SECONDS)) running.destroyForcibly().waitFor()
        process = null
    }

    override fun close() {
        stop()
        directory.deleteRecursively()
    }

    private fun awaitReady() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(START_SECONDS)
        while (System.nanoTime() < deadline) {
            if (!isRunning) break
            if (answers()) return
            Thread.sleep(POLL_MILLIS)
        }
        val output = log.readText().takeLast(LOG_TAIL)
        close()
        error("Qdrant from ${binary.path} did not become ready:\n$output")
    }

    private fun answers(): Boolean = runCatching {
        val connection = URI("http://$host:$restPort/readyz").toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = PROBE_MILLIS
        connection.readTimeout = PROBE_MILLIS
        connection.responseCode == HttpURLConnection.HTTP_OK
    }.getOrDefault(false)

    internal companion object {
        private const val START_SECONDS = 30L
        private const val STOP_SECONDS = 10L
        private const val POLL_MILLIS = 50L
        private const val PROBE_MILLIS = 1_000
        private const val LOG_TAIL = 4_000

        fun freePort(): Int = ServerSocket(0).use { it.localPort }
    }
}
