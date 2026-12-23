package dev.kdrant.cli

import dev.kdrant.KdrantException
import dev.kdrant.QdrantClient
import dev.kdrant.transport.rest.Kdrant

/**
 * The command line, with everything that touches the outside world passed in.
 *
 * `main` is three lines in `nativeMain`; this is the part with the decisions in it, and it takes its
 * filesystem, its environment and its output as parameters so those decisions can be tested without a
 * process, a Qdrant or a terminal.
 *
 * @return the process exit code. `0` for success, `1` for a failure the user can act on or a check that
 *   answered no, `2` for being asked to do something that is not a command.
 */
internal suspend fun run(
    argv: List<String>,
    files: Files,
    environment: (String) -> String?,
    out: (String) -> Unit,
    err: (String) -> Unit,
    connect: (Arguments) -> QdrantClient = { openClient(it, files) },
): Int {
    val arguments = Arguments.parse(argv, environment)
    val command = arguments.positional.firstOrNull()

    val askedForHelp = arguments.flag("help") || command == "help"
    if (command == null || askedForHelp) {
        Commands.help(out)
        // Asking for help is not a usage error, even though being given nothing at all is. A script
        // doing `kdrant --help && ...` should carry on.
        return if (askedForHelp) 0 else USAGE_ERROR
    }

    return try {
        connect(arguments).use { client ->
            when (command) {
                // health is the one command whose exit code is its answer rather than its success, so
                // it reports its own: a node that is alive and not ready has not failed, and a script
                // asking `kdrant health && ...` still needs to stop.
                "health" -> return Commands.health(client, out)
                "collections" -> Commands.collections(client, out)
                "collection" -> Commands.collection(client, arguments, out)
                "scroll" -> Commands.scroll(client, arguments, out)
                "search" -> Commands.search(client, arguments, out)
                // Like health, these two answer a question, and the exit code is the answer.
                "check-filter" -> return Checks.filter(client, arguments, files, out)
                "recall" -> return Checks.recall(client, arguments, files, out)
                "plan" -> return Declarations.plan(client, arguments, files, out)
                "apply" -> return Declarations.apply(client, arguments, files, out)
                "snapshot" -> Commands.snapshot(client, arguments, files, out)
                "storage-snapshot" -> Commands.storageSnapshot(client, arguments, files, out)
                "migrate" -> Commands.migrate(client, arguments, files, out)
                else -> {
                    err("unknown command '$command'")
                    Commands.help(err)
                    return USAGE_ERROR
                }
            }
        }
        0
    } catch (e: CliFailure) {
        err("kdrant: ${e.message}")
        USAGE_ERROR
    } catch (e: KdrantException) {
        // The failure a caller acts on, phrased for someone at a terminal rather than for a log
        // aggregator. Retryable is worth saying out loud here: it is the difference between waiting
        // and paging somebody.
        err("kdrant: ${e.message}")
        if (e.retryable) err("this one is worth retrying; the cluster is in a state that clears.")
        FAILURE
    } catch (e: IllegalArgumentException) {
        err("kdrant: ${e.message}")
        USAGE_ERROR
    } catch (e: IllegalStateException) {
        err("kdrant: ${e.message}")
        FAILURE
    }
}

/** Opens the client the connection flags describe. Separated so [run] can be given a fake one. */
internal fun openClient(arguments: Arguments, files: Files): QdrantClient = Kdrant(
    host = arguments.host,
    port = arguments.port,
) {
    apiKey = arguments.apiKey
    useTls = arguments.useTls || arguments.caFile != null
    trustAnchors = arguments.trustAnchors { path ->
        files.read(path) ?: fail("could not read the CA bundle at $path")
    }
}

private const val FAILURE = 1
private const val USAGE_ERROR = 2
