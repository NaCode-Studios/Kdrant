package dev.kdrant.ksp

import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeAlias
import com.google.devtools.ksp.symbol.Modifier
import com.google.devtools.ksp.symbol.Visibility

/** Reads a class the way kotlinx.serialization writes it. Whatever it refuses, it reports where it stands. */
internal class PayloadReader(private val logger: KSPLogger) {

    fun read(declaration: KSClassDeclaration): Payload? {
        val visibility = declaration.visibleAs()
        val refusal = when {
            declaration.classKind != ClassKind.CLASS -> "is for a class, and this is not one"
            declaration.typeParameters.isNotEmpty() -> "cannot key a class with type parameters"
            visibility == null -> "needs a class its generated keys can name, public or internal"
            else -> null
        }
        if (refusal != null) {
            logger.error("@TypedPayload $refusal", declaration)
            return null
        }
        return Payload(
            packageName = declaration.packageName.asString(),
            className = declaration.nameInPackage(),
            visibility = visibility.orEmpty(),
            properties = declaration.storedProperties().map { read(it, declaration) },
        )
    }

    private fun read(property: KSPropertyDeclaration, owner: KSClassDeclaration): Property {
        val index = property.annotation(Names.INDEXED)
        val declared = index?.argument("type")?.toString()?.substringAfterLast('.') ?: BY_PROPERTY
        val type = when (declared) {
            "TEXT", "UUID", "KEYWORD" -> KeyType.Simple(Names.STRING)
            "DATETIME" -> KeyType.Simple(Names.DATETIME)
            else -> if (property.hasOwnSerializer()) opaque else keyType(property.type.resolve(), owner)
        }
        return Property(
            name = property.simpleName.asString(),
            key = property.serialName(),
            type = type,
            index = index?.let { indexOf(it, declared, type, property) },
        )
    }

    /** Nothing is known of how the value is written, so nothing is offered to compare it with. */
    private val opaque = KeyType.Simple(Names.KEY)

    // --- Types ------------------------------------------------------------------------------------

    private fun keyType(type: KSType, owner: KSClassDeclaration): KeyType {
        val element = type.element()
        val declaration = (element ?: type).stored()
        val name = declaration?.qualifiedName?.asString()
        return when {
            declaration == null || declaration.hasOwnSerializer() -> opaque
            name in SIMPLE -> KeyType.Simple(SIMPLE.getValue(name.orEmpty()))
            declaration.classKind == ClassKind.ENUM_CLASS && declaration.visibleAs() != null -> declaration.choice()
            declaration.annotation(Names.TYPED_PAYLOAD) != null -> KeyType.Nested(
                keys = listOf(declaration.packageName.asString(), keysNameOf(declaration.nameInPackage()))
                    .filter { it.isNotEmpty() }.joinToString("."),
                isList = element != null,
                carriesIndexes = !declaration.reaches(owner) && declaration.declaresIndexes(),
            )
            else -> opaque
        }
    }

    /** What a list or an array holds, one level down, which is as far as Qdrant looks into one. */
    private fun KSType.element(): KSType? {
        val declaration = expanded().declaration
        val name = declaration.qualifiedName?.asString()
        return expanded().arguments.singleOrNull()?.type?.resolve()?.takeIf { name in LISTS }
    }

    /** The class a value is written as: an alias stands for its type, and a value class for what it wraps. */
    private fun KSType.stored(): KSClassDeclaration? {
        val declaration = expanded().declaration as? KSClassDeclaration ?: return null
        val name = declaration.qualifiedName?.asString()
        val wraps = Modifier.VALUE in declaration.modifiers || Modifier.INLINE in declaration.modifiers
        if (!wraps || name in SIMPLE || declaration.hasOwnSerializer()) return declaration
        return declaration.primaryConstructor?.parameters?.singleOrNull()?.type?.resolve()?.stored()
    }

    private fun KSType.expanded(): KSType {
        var type = this
        while (true) type = (type.declaration as? KSTypeAlias)?.type?.resolve() ?: return type
    }

    private fun KSClassDeclaration.choice() = KeyType.Choice(
        enum = qualifiedName?.asString().orEmpty(),
        entries = declarations.filterIsInstance<KSClassDeclaration>()
            .filter { it.classKind == ClassKind.ENUM_ENTRY }
            .associate { it.simpleName.asString() to it.serialName() },
    )

    // --- Indexes ----------------------------------------------------------------------------------

    private fun indexOf(index: KSAnnotation, declared: String, type: KeyType, at: KSPropertyDeclaration): String? {
        val chosen = declared.takeIf { it != BY_PROPERTY }?.lowercase()?.replaceFirstChar(Char::uppercase)
        val kind = chosen ?: type.naturalIndex()
        if (kind == null) {
            logger.error("@Indexed cannot tell which index this type wants. Say it with type = IndexType...", at)
            return null
        }
        val roles = listOf(Triple("tenant", "isTenant", TENANTS), Triple("principal", "isPrincipal", PRINCIPALS))
            .filter { (role) -> index.argument(role) == true }
        roles.filter { (_, _, kinds) -> kind !in kinds }.forEach { (role) ->
            logger.error("$role = true means nothing to a ${kind.lowercase()} index", at)
        }
        val arguments = roles.map { (_, parameter) -> "$parameter = true" } +
            if (kind == "Text") listOf("phraseMatching = true") else emptyList()
        return "$kind(${arguments.joinToString()})"
    }

    private fun KeyType.naturalIndex(): String? = when (this) {
        is KeyType.Choice -> "Keyword"
        is KeyType.Simple -> NATURAL[type]
        is KeyType.Nested -> null
    }

    private fun KSClassDeclaration.declaresIndexes(seen: Set<KSClassDeclaration> = emptySet()): Boolean =
        this !in seen &&
            storedProperties().any { property ->
                property.annotation(Names.INDEXED) != null ||
                    property.objectInside()?.declaresIndexes(seen + this) == true
            }

    /** A class that holds itself has keys without end, and nobody indexes those. */
    private fun KSClassDeclaration.reaches(
        target: KSClassDeclaration,
        seen: Set<KSClassDeclaration> = emptySet(),
    ): Boolean = this == target ||
        this !in seen &&
        storedProperties().any { it.objectInside()?.reaches(target, seen + this) == true }

    private fun KSPropertyDeclaration.objectInside(): KSClassDeclaration? {
        val type = type.resolve()
        return (type.element() ?: type).stored()?.takeIf { it.annotation(Names.TYPED_PAYLOAD) != null }
    }

    private companion object {
        const val BY_PROPERTY = "BY_PROPERTY"

        val SIMPLE: Map<String?, String> = buildMap {
            put("kotlin.String", Names.STRING)
            put("kotlin.Boolean", Names.BOOLEAN)
            listOf("Byte", "Short", "Int", "Long").forEach { put("kotlin.$it", "${Names.INTEGER}<kotlin.$it>") }
            listOf("Float", "Double").forEach { put("kotlin.$it", Names.DECIMAL) }
            listOf("kotlin.time.Instant", "kotlinx.datetime.Instant", "kotlinx.datetime.LocalDate")
                .forEach { put(it, Names.DATETIME) }
            put("kotlinx.datetime.LocalDateTime", Names.DATETIME)
            put("kotlin.uuid.Uuid", Names.STRING)
            put("dev.kdrant.model.GeoPoint", Names.GEO)
        }

        val NATURAL: Map<String, String> = buildMap {
            put(Names.STRING, "Keyword")
            put(Names.BOOLEAN, "Bool")
            listOf("Byte", "Short", "Int", "Long").forEach { put("${Names.INTEGER}<kotlin.$it>", "Integer") }
            put(Names.DECIMAL, "Float")
            put(Names.DATETIME, "Datetime")
            put(Names.GEO, "Geo")
        }

        val TENANTS = setOf("Keyword", "Uuid")
        val PRINCIPALS = setOf("Integer", "Float", "Datetime")

        val LISTS = listOf("Collection", "List", "MutableList", "Set", "MutableSet").map { "kotlin.collections.$it" } +
            "kotlin.Array"
    }
}

// --- What kotlinx.serialization does with a declaration --------------------------------------------

private const val SERIAL_NAME = "kotlinx.serialization.SerialName"
private const val SERIALIZABLE = "kotlinx.serialization.Serializable"
private const val TRANSIENT = "kotlinx.serialization.Transient"

/** The properties that reach the payload and that code outside the class can name. */
private fun KSClassDeclaration.storedProperties(): List<KSPropertyDeclaration> = getAllProperties().filter {
    it.hasBackingField &&
        !it.isDelegated() &&
        it.annotation(TRANSIENT) == null &&
        it.getVisibility() in setOf(Visibility.PUBLIC, Visibility.INTERNAL)
}.toList()

/**
 * Whether the type of every property is known yet. Only those are asked about: a class may use its own keys in
 * a function or a companion, and they are not there until this has run.
 */
internal fun KSClassDeclaration.isResolved(): Boolean = storedProperties().all { it.type.resolve().isKnown() }

private fun KSType.isKnown(): Boolean = !isError && arguments.all { it.type?.resolve()?.isKnown() ?: true }

private fun KSAnnotated.serialName(): String = annotation(SERIAL_NAME)?.argument("value") as? String
    ?: when (this) {
        is KSPropertyDeclaration -> simpleName.asString()
        is KSClassDeclaration -> simpleName.asString()
        else -> error("only a property and an enum entry have a name in a payload")
    }

/** With a serializer of its own, a value may be written as anything. */
private fun KSAnnotated.hasOwnSerializer(): Boolean {
    val with = annotation(SERIALIZABLE)?.argument("with") as? KSType ?: return false
    return with.declaration.qualifiedName?.asString() != "kotlinx.serialization.KSerializer"
}

private fun KSAnnotated.annotation(name: String): KSAnnotation? = annotations.firstOrNull {
    it.shortName.asString() == name.substringAfterLast('.') &&
        it.annotationType.resolve().declaration.qualifiedName?.asString() == name
}

private fun KSAnnotation.argument(name: String): Any? = arguments.firstOrNull { it.name?.asString() == name }?.value

/** The keyword its keys are declared with, and null when some class around it hides it. */
private fun KSClassDeclaration.visibleAs(): String? {
    val around = generateSequence(this) {
        it.parentDeclaration as? KSClassDeclaration
    }.map { it.getVisibility() }.toSet()
    return when {
        around == setOf(Visibility.PUBLIC) -> "public"
        around.all { it == Visibility.PUBLIC || it == Visibility.INTERNAL } -> "internal"
        else -> null
    }
}

private fun KSClassDeclaration.nameInPackage(): String =
    generateSequence(this) { it.parentDeclaration as? KSClassDeclaration }.toList().asReversed()
        .joinToString(".") { it.simpleName.asString() }
