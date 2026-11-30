package io.kudos.ability.data.memdb.redis.serializer

import java.io.ObjectInputFilter
import java.io.Serializable
import java.lang.reflect.Modifier

/**
 * Which classes a Redis value may materialize as when it is read back.
 *
 * Redis values that carry their own type (JDK serialization, fastjson `@type`) are a code-execution
 * and side-effect channel for whoever can write to Redis: a planted payload names a class and the
 * reader builds it. Every node reads the shared cache and pub/sub channels, so one write reaches all
 * of them. The readers therefore only build the project's own types and the JDK/Kotlin value and
 * collection types they are made of; everything else is refused.
 *
 * An entry ending in `.` is a package prefix; any other entry names exactly one class. Entries in
 * [DENIED] are refused even under an allowed prefix.
 *
 * Fastjson needs a narrower rule than JDK serialization, because it builds any class with a no-arg
 * constructor and setters, `Serializable` or not (a `java.util.logging.FileHandler`, a
 * `java.util.Timer`, a proxy for an interface). For it, classes outside `io.kudos.` and the configured
 * extras must also be concrete and `Serializable` ([isAllowedForJson]). Project types are exempt on
 * purpose: cached `io.kudos` values are plain data classes, and fastjson-cached ones need not be
 * `Serializable`.
 *
 * @param extra additional entries for an instance whose values use other types (for example
 *   `org.springframework.security.oauth2.core.` for stored OAuth2 authorization requests); configured
 *   per Redis instance through `kudos.ability.data.redis.redis-map.<name>.deserialization-allow-list`
 * @author AI: Claude Code
 * @since 1.0.0
 */
internal class RedisDeserializationAllowList(extra: Collection<String> = emptyList()) {

    private val extraEntries: List<String> = extra.map(String::trim).filter(String::isNotEmpty).distinct()

    private val entries: List<String> = (DEFAULT_ENTRIES + extraEntries).distinct()

    /** Whether a class of this binary name may be read back through JDK serialization. */
    fun isAllowed(className: String): Boolean =
        DENIED.none { matches(it, className) } && entries.any { matches(it, className) }

    /**
     * Whether fastjson may build [type] for a payload's `@type`: allowed by name, and, unless it is a
     * project type or a configured extra, a concrete `Serializable` value class.
     */
    fun isAllowedForJson(type: Class<*>): Boolean {
        if (!isAllowed(type.name)) return false
        if (matches(PROJECT_PREFIX, type.name) || extraEntries.any { matches(it, type.name) }) return true
        return Serializable::class.java.isAssignableFrom(type) &&
            !type.isInterface && !Modifier.isAbstract(type.modifiers)
    }

    /**
     * JDK serialization filter applying this list. Array types are judged by their element type; deep,
     * huge or reference-heavy streams are refused outright, since they exhaust memory or CPU before
     * any class check could help.
     */
    fun objectInputFilter(): ObjectInputFilter = ObjectInputFilter { info ->
        val serialClass = info.serialClass()
        when {
            info.depth() > MAX_DEPTH || info.references() > MAX_REFERENCES ||
                info.streamBytes() > MAX_STREAM_BYTES || info.arrayLength() > maxArrayLength(serialClass) ->
                ObjectInputFilter.Status.REJECTED
            serialClass == null -> ObjectInputFilter.Status.UNDECIDED
            else -> {
                var element: Class<*> = serialClass
                while (element.isArray) element = element.componentType
                if (element.isPrimitive || isAllowed(element.name)) ObjectInputFilter.Status.ALLOWED
                else ObjectInputFilter.Status.REJECTED
            }
        }
    }

    /**
     * The JDK allocates an array at its declared length before reading any element, so the cap depends
     * on the element type: byte arrays (WebSocket binary frames) may be long, any other array is kept
     * to [MAX_ELEMENT_ARRAY_LENGTH] elements so a tiny payload cannot demand gigabytes.
     */
    private fun maxArrayLength(arrayClass: Class<*>?): Long =
        if (arrayClass?.componentType == java.lang.Byte.TYPE) MAX_ARRAY_LENGTH else MAX_ELEMENT_ARRAY_LENGTH

    private fun matches(entry: String, className: String): Boolean =
        if (entry.endsWith('.')) className.startsWith(entry) else className == entry

    companion object {

        private const val PROJECT_PREFIX = "io.kudos."

        /** The project's own types and the JDK/Kotlin types they are built from. */
        val DEFAULT_ENTRIES: List<String> = listOf(
            PROJECT_PREFIX,
            "java.lang.",
            "java.util.",
            "java.time.",
            "java.math.",
            "kotlin.",
            // Spring's cache key for multi-argument @Cacheable methods; it travels in cache messages.
            "org.springframework.cache.interceptor.SimpleKey",
        )

        /** Refused even under an allowed prefix: these load or run code, or touch files and threads. */
        val DENIED: List<String> = listOf(
            "java.lang.invoke.",
            "java.lang.reflect.",
            "java.lang.ProcessBuilder",
            "java.lang.Runtime",
            "java.lang.ClassLoader",
            "java.lang.Thread",
            "java.lang.ThreadGroup",
            "java.util.logging.",
            "java.util.zip.",
            "java.util.jar.",
            "java.util.prefs.",
            "java.util.Timer",
            "java.util.TimerTask",
            "java.util.ServiceLoader",
        )

        /** Deepest object graph accepted; real cache values are shallow, nested sets beyond this are a DoS. */
        const val MAX_DEPTH: Long = 20

        /** Most back-references accepted in one value. */
        const val MAX_REFERENCES: Long = 1_000_000

        /** Largest serialized value accepted, in bytes. */
        const val MAX_STREAM_BYTES: Long = 64L * 1024 * 1024

        /** Longest byte array accepted (a WebSocket binary frame travels as one byte array). */
        const val MAX_ARRAY_LENGTH: Long = 32L * 1024 * 1024

        /** Longest array of any other element type accepted. */
        const val MAX_ELEMENT_ARRAY_LENGTH: Long = 1024L * 1024
    }
}
