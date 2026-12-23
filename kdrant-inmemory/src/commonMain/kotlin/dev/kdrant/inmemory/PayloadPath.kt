package dev.kdrant.inmemory

import dev.kdrant.KdrantException
import dev.kdrant.model.Payload
import dev.kdrant.model.WithPayload
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/** One step of a payload key: `authors[].name` is a field, then every element, then a field. */
internal sealed interface Step {
    data class Field(val name: String) : Step
    data class At(val index: Int) : Step
    data object Each : Step
}

private val STEP = Regex("""(?:^|\.)(?:"([^"]+)"|([^."\[\]]+))|\[(\d*)]""")

/** Reads a payload key the way Qdrant does. A field whose own name has a dot in it is written in quotes. */
internal fun parsePath(key: String): List<Step> {
    val steps = mutableListOf<Step>()
    var end = 0
    for (match in STEP.findAll(key)) {
        if (match.range.first != end) break
        end = match.range.last + 1
        val (quoted, plain, index) = match.destructured
        steps += when {
            quoted.isNotEmpty() -> Step.Field(quoted)
            plain.isNotEmpty() -> Step.Field(plain)
            index.isEmpty() -> Step.Each
            else -> Step.At(index.toIntOrNull() ?: Int.MAX_VALUE)
        }
    }
    if (steps.isEmpty() || end != key.length || steps.first() !is Step.Field) {
        throw KdrantException.InvalidRequest("'$key' is not a payload key")
    }
    return steps
}

/** What a payload holds under a key. Several values when the key goes through an array, none when it is absent. */
internal fun JsonElement.at(path: List<Step>): List<JsonElement> = path.fold(listOf(this)) { found, step ->
    found.flatMap { value ->
        when (step) {
            is Step.Field -> listOfNotNull((value as? JsonObject)?.get(step.name))
            is Step.At -> listOfNotNull((value as? JsonArray)?.getOrNull(step.index))
            Step.Each -> (value as? JsonArray).orEmpty()
        }
    }
}

/** The same, with an array read as the values in it, which is how a condition sees one. */
internal fun JsonElement.valuesAt(path: List<Step>): List<JsonElement> =
    at(path).flatMap { if (it is JsonArray) it else listOf(it) }

/**
 * Merges [change] into the object at [path]. What is in the way is replaced: a number where the path needs an
 * object becomes one, and a missing array becomes an empty one.
 */
internal fun JsonElement?.mergedAt(path: List<Step>, change: Payload): JsonElement {
    if (path.isEmpty()) return (this as? JsonObject).orEmpty().merged(change)
    val rest = path.drop(1)
    return when (val step = path.first()) {
        is Step.Field -> {
            val fields = (this as? JsonObject).orEmpty()
            JsonObject(fields + (step.name to fields[step.name].mergedAt(rest, change)))
        }
        is Step.At -> JsonArray(
            (this as? JsonArray).orEmpty().mapIndexed { i, element ->
                if (i == step.index) element.mergedAt(rest, change) else element
            },
        )
        Step.Each -> JsonArray((this as? JsonArray).orEmpty().map { it.mergedAt(rest, change) })
    }
}

/** A key set to null is a key removed. */
private fun Map<String, JsonElement>.merged(change: Payload): JsonObject =
    JsonObject((this + change).filterNot { (key, _) -> change[key] === JsonNull })

/** Removes what is at [path]. Ending on `[]` empties the array, and ending on `[3]` removes nothing. */
internal fun JsonElement.without(path: List<Step>): JsonElement {
    val rest = path.drop(1)
    val step = path.first()
    return when {
        step is Step.Field && this is JsonObject -> when {
            step.name !in this -> this
            rest.isEmpty() -> JsonObject(this - step.name)
            else -> JsonObject(this + (step.name to getValue(step.name).without(rest)))
        }
        step === Step.Each && this is JsonArray ->
            JsonArray(if (rest.isEmpty()) emptyList() else map { it.without(rest) })
        step is Step.At && this is JsonArray && rest.isNotEmpty() ->
            JsonArray(mapIndexed { i, element -> if (i == step.index) element.without(rest) else element })
        else -> this
    }
}

/** The payload a read returns. */
internal fun Payload.selected(selector: WithPayload): Payload? = when (selector) {
    WithPayload.All -> this
    WithPayload.None -> null
    is WithPayload.Include -> kept(selector.fields.map(::parsePath)) as JsonObject
    is WithPayload.Exclude ->
        selector.fields.fold<String, JsonElement>(this) { left, field -> left.without(parsePath(field)) } as JsonObject
}

private fun JsonElement.kept(paths: List<List<Step>>): JsonElement = when {
    paths.any { it.isEmpty() } -> this
    this is JsonObject -> JsonObject(
        buildMap {
            for ((name, value) in this@kept) {
                val into = paths.filter { it.first() == Step.Field(name) }.map { it.drop(1) }
                if (into.isNotEmpty()) put(name, value.kept(into))
            }
        },
    )
    this is JsonArray -> {
        val into = paths.filter { it.first() === Step.Each }.map { it.drop(1) }
        JsonArray(if (into.isEmpty()) emptyList() else map { it.kept(into) })
    }
    else -> this
}
