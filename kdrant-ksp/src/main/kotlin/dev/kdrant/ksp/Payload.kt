package dev.kdrant.ksp

/** What is generated for one class, with nothing of KSP left in it. */
internal class Payload(
    val packageName: String,
    /** The class as its own package writes it, such as `Library.Book`. */
    val className: String,
    val visibility: String,
    val properties: List<Property>,
) {
    val keysName: String = keysNameOf(className)
}

/** `Library.Book` gets `LibraryBookKeys`, so two nested classes of one name do not meet in one file. */
internal fun keysNameOf(className: String): String = className.replace(".", "") + "Keys"

internal class Property(
    /** Its name in Kotlin. */
    val name: String,
    /** Its name in the payload. */
    val key: String,
    val type: KeyType,
    /** The index it declares, as the constructor call that describes it inside `PayloadIndexParams`. */
    val index: String?,
)

/** Which class of key a property gets. */
internal sealed interface KeyType {
    /** A key class whose constructor takes the path alone. */
    class Simple(val type: String) : KeyType

    /** An enum, matched by the name each entry is serialized under. */
    class Choice(val enum: String, val entries: Map<String, String>) : KeyType

    /** Another class with keys of its own. */
    class Nested(val keys: String, val isList: Boolean, val carriesIndexes: Boolean) : KeyType
}

internal object Names {
    private const val PACKAGE = "dev.kdrant.payload"
    const val TYPED_PAYLOAD = "$PACKAGE.TypedPayload"
    const val INDEXED = "$PACKAGE.Indexed"
    const val KEY = "$PACKAGE.PayloadKey"
    const val KEYS = "$PACKAGE.PayloadKeys"
    const val MATCH = "$PACKAGE.MatchKey"
    const val INTEGER = "$PACKAGE.IntegerKey"
    const val DECIMAL = "$PACKAGE.DecimalKey"
    const val BOOLEAN = "$PACKAGE.BooleanKey"
    const val STRING = "$PACKAGE.StringKey"
    const val DATETIME = "$PACKAGE.DatetimeKey"
    const val GEO = "$PACKAGE.GeoKey"
    const val PARAMS = "dev.kdrant.model.PayloadIndexParams"
    const val PRIMITIVE = "kotlinx.serialization.json.JsonPrimitive"
}

// --- Kotlin --------------------------------------------------------------------------------------

/**
 * Classes are imported rather than written in full, because inside the generated class a payload property called
 * `dev` or `com` would stand in front of the package. Of two classes with one name the second gets an alias.
 */
private class Imports {
    private val names = mutableMapOf<String, String>()

    fun use(qualifiedName: String): String {
        val type = qualifiedName.substringBefore('<')
        if ('.' !in type || type.startsWith("kotlin.")) return qualifiedName
        val short = names.getOrPut(type) {
            val simple = type.substringAfterLast('.')
            if (simple in names.values) "$simple${names.size}" else simple
        }
        return short + qualifiedName.removePrefix(type)
    }

    override fun toString(): String = names.entries.sortedBy { it.key }.joinToString("") { (type, short) ->
        val path = type.split('.').joinToString(".") { it.identifier() }
        "import $path${if (type.endsWith(".$short")) "" else " as $short"}\n"
    }
}

internal fun Payload.toKotlin(): String {
    val imports = Imports()
    val base = imports.use(Names.KEYS)
    val body = properties.joinToString("") { "    ${it.toKotlin(imports)}\n" } + indexes(imports)
    val header = if (packageName.isEmpty()) {
        ""
    } else {
        "package ${packageName.split(".").joinToString(".") {
            it.identifier()
        }}\n\n"
    }
    return """
        |// Written by kdrant-ksp from $className. An edit here is lost with the next build.
        |@file:Suppress("DEPRECATION")
        |
        |$header$imports
        |/** The payload keys of `$className`. The companion holds those of a payload that is one. */
        |$visibility open class $keysName(prefix: String) : $base(prefix) {
        |$body
        |    public companion object : $keysName("")
        |}
        |
    """.trimMargin()
}

private fun Property.toKotlin(imports: Imports): String {
    val declaration = "public val ${name.identifier()}"
    return when (type) {
        is KeyType.Simple -> imports.use(type.type).let { "$declaration: $it = $it(at(${path().literal()}))" }
        is KeyType.Choice -> {
            val (match, primitive, enum) = listOf(Names.MATCH, Names.PRIMITIVE, type.enum).map(imports::use)
            val cases = type.entries.entries.joinToString("; ") { (entry, key) ->
                "$enum.${entry.identifier()} -> $primitive(${key.literal()})"
            }
            "$declaration: $match<$enum> = $match(at(${path().literal()})) { when (it) { $cases } }"
        }
        // Built when it is asked for, because a comment may well hold a list of comments.
        is KeyType.Nested -> {
            val inside = path() + if (type.isList) "[]." else "."
            imports.use(type.keys).let { "$declaration: $it get() = $it(at(${inside.literal()}))" }
        }
    }
}

private fun Payload.indexes(imports: Imports): String {
    val own = properties.mapNotNull { property ->
        property.index?.let { "        this.${property.name.identifier()}.path to ${imports.use(Names.PARAMS)}.$it,\n" }
    }
    val inside = properties.filter { (it.type as? KeyType.Nested)?.carriesIndexes == true }
    if (own.isEmpty() && inside.isEmpty()) return ""
    val types = "<String, ${imports.use(Names.PARAMS)}>"
    val nested = inside.joinToString("") { " + this.${it.name.identifier()}.indexes()" }
    return "\n    override fun indexes(): Map$types = mapOf$types(\n${own.joinToString("")}    )$nested\n"
}

/** Qdrant reads a dot and a bracket as a way into an object unless the name around them is quoted. */
private fun Property.path(): String = if (PLAIN_KEY.matches(key)) key else "\"$key\""

private val PLAIN_KEY = Regex("[A-Za-z0-9_-]+")

private fun String.literal(): String =
    "\"" + replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$").replace("\n", "\\n") + "\""

private fun String.identifier(): String = if (PLAIN_NAME.matches(this) && this !in KEYWORDS) this else "`$this`"

private val PLAIN_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")

private val KEYWORDS = setOf(
    "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in", "interface", "is", "null",
    "object", "package", "return", "super", "this", "throw", "true", "try", "typealias", "typeof", "val", "var",
    "when", "while",
)
