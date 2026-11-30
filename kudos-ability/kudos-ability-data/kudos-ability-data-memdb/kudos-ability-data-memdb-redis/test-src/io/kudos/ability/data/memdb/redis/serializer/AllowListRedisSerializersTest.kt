package io.kudos.ability.data.memdb.redis.serializer

import evil.test.OutsideAllowList
import org.springframework.data.redis.serializer.JdkSerializationRedisSerializer
import org.springframework.data.redis.serializer.SerializationException
import java.io.Serializable
import java.math.BigDecimal
import java.net.URI
import java.net.URL
import java.time.Instant
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure unit test of the allow-list Redis serializers: values of the project's own types and the
 * JDK/Kotlin types they are built from round-trip, while any other class in a Redis payload (a
 * deserialization gadget planted by whoever can write to Redis) is refused instead of instantiated.
 *
 * @author AI: Claude Code
 * @since 1.0.0
 */
internal class AllowListRedisSerializersTest {

    data class Sample(
        val id: String = "",
        val at: Instant = Instant.EPOCH,
        val local: LocalDateTime = LocalDateTime.of(2026, 1, 1, 0, 0),
        val amount: BigDecimal = BigDecimal.ZERO,
        val tags: Set<String> = emptySet(),
        val items: List<String> = emptyList(),
        val kind: Kind = Kind.A,
    ) : Serializable

    enum class Kind { A, B }

    data class FastSample(
        val id: String = "",
        val at: Instant = Instant.EPOCH,
        val local: LocalDateTime = LocalDateTime.of(2026, 1, 1, 0, 0),
        val amount: BigDecimal = BigDecimal.ZERO,
        val items: List<String> = emptyList(),
        val kind: Kind = Kind.A,
    )

    private val sample = Sample(
        id = "s-1",
        at = Instant.parse("2026-11-30T00:00:00Z"),
        amount = BigDecimal("12.50"),
        tags = linkedSetOf("x", "y"),
        items = listOf("a", "b"),
        kind = Kind.B,
    )

    // ---- JDK ----

    @Test
    fun jdkRoundTripsProjectAndJdkTypes() {
        val serializer = AllowListJdkSerializationRedisSerializer()
        assertEquals(sample, serializer.deserialize(serializer.serialize(sample)))
        assertEquals(emptySet<String>(), serializer.deserialize(serializer.serialize(emptySet<String>())))
        assertEquals(listOf(1L, 2L), serializer.deserialize(serializer.serialize(listOf(1L, 2L))))
        assertEquals(mapOf("k" to "v"), serializer.deserialize(serializer.serialize(mapOf("k" to "v"))))
    }

    @Test
    fun jdkRefusesClassesOutsideTheAllowList() {
        val plain = JdkSerializationRedisSerializer()
        val serializer = AllowListJdkSerializationRedisSerializer()
        assertFailsWith<SerializationException> { serializer.deserialize(plain.serialize(URL("https://example.test/"))) }
        assertFailsWith<SerializationException> { serializer.deserialize(plain.serialize(OutsideAllowList("x"))) }
        assertFailsWith<SerializationException> {
            serializer.deserialize(plain.serialize(arrayListOf<Any>(OutsideAllowList("nested"))))
        }
    }

    @Test
    fun jdkAcceptsAConfiguredExtraPrefix() {
        val serializer = AllowListJdkSerializationRedisSerializer(listOf("evil.test."))
        val value = OutsideAllowList("ok")
        assertEquals(value, serializer.deserialize(serializer.serialize(value)))
    }

    @Test
    fun jdkRefusesOversizedAndOverlyDeepStreams() {
        val plain = JdkSerializationRedisSerializer()
        val serializer = AllowListJdkSerializationRedisSerializer()
        val huge = ByteArray((RedisDeserializationAllowList.MAX_ARRAY_LENGTH + 1).toInt())
        assertFailsWith<SerializationException> { serializer.deserialize(plain.serialize(huge)) }
        // Non-byte arrays are capped by element count, since the JDK allocates them before reading.
        val wide = LongArray((RedisDeserializationAllowList.MAX_ELEMENT_ARRAY_LENGTH + 1).toInt())
        assertFailsWith<SerializationException> { serializer.deserialize(plain.serialize(wide)) }
        val frame = ByteArray(2 * 1024 * 1024)
        assertEquals(frame.size, (serializer.deserialize(serializer.serialize(frame)) as ByteArray).size)
        var deep: Any = "leaf"
        repeat(RedisDeserializationAllowList.MAX_DEPTH.toInt() + 5) { deep = arrayListOf(deep) }
        assertFailsWith<SerializationException> { serializer.deserialize(plain.serialize(deep)) }
        val shallow = arrayListOf(arrayListOf(arrayListOf("ok")))
        assertEquals(shallow, serializer.deserialize(serializer.serialize(shallow)))
    }

    @Test
    fun jdkStaysAJdkSerializer() {
        // RedisTemplate wiring and existing checks rely on the JDK serializer type.
        assertTrue(AllowListJdkSerializationRedisSerializer() is JdkSerializationRedisSerializer)
    }

    // ---- fastjson ----

    @Test
    fun fastjsonRoundTripsProjectAndJdkTypes() {
        val serializer = AllowListFastJsonRedisSerializer()
        // Set-typed properties are left out: fastjson writes them as `Set[...]`, which its own
        // GenericFastJsonRedisSerializer cannot read back either.
        val value = sample.copy(tags = emptySet()).let { FastSample(it.id, it.at, it.local, it.amount, it.items, it.kind) }
        assertEquals(value, serializer.deserialize(serializer.serialize(value)))
        assertEquals(mapOf("at" to "x"), serializer.deserialize(serializer.serialize(mapOf("at" to "x"))))
        assertNull(serializer.deserialize(null))
        assertNull(serializer.deserialize(ByteArray(0)))
    }

    @Test
    fun fastjsonRefusesTypesOutsideTheAllowList() {
        val serializer = AllowListFastJsonRedisSerializer()
        val url = """{"@type":"java.net.URL","val":"https://example.test/"}"""
        val outside = """{"@type":"evil.test.OutsideAllowList","value":"x"}"""
        listOf(url, outside).forEach { payload ->
            val result = runCatching { serializer.deserialize(payload.toByteArray()) }
            assertFalse(
                result.getOrNull() is URL || result.getOrNull() is OutsideAllowList,
                "payload must not be materialized as its @type: $payload -> ${result.getOrNull()}",
            )
        }
    }

    @Test
    fun fastjsonRefusesJdkClassesWithSideEffectsEvenUnderAllowedPackages() {
        // fastjson builds any class with a no-arg constructor, Serializable or not.
        val serializer = AllowListFastJsonRedisSerializer()
        listOf(
            "java.util.logging.FileHandler" to java.util.logging.FileHandler::class.java,
            "java.util.Timer" to java.util.Timer::class.java,
            "java.lang.AutoCloseable" to AutoCloseable::class.java,
            "java.util.concurrent.ThreadPoolExecutor" to java.util.concurrent.ThreadPoolExecutor::class.java,
        ).forEach { (name, type) ->
            val payload = "{\"@type\":\"$name\"}"
            val result = runCatching { serializer.deserialize(payload.toByteArray()) }.getOrNull()
            assertFalse(type.isInstance(result), "$name must not be built: $result")
        }
    }

    @Test
    fun fastjsonReadsAnUnlistedNestedTypeAsPlainJson() {
        val serializer = AllowListFastJsonRedisSerializer()
        val payload = """{"@type":"java.util.HashMap","u":{"@type":"java.net.URL","val":"https://example.test/"}}"""
        val result = serializer.deserialize(payload.toByteArray()) as Map<*, *>
        assertFalse(result["u"] is URL, "the nested URL stays plain JSON: ${result["u"]}")
    }

    @Test
    fun fastjsonAcceptsAConfiguredExtraPrefix() {
        val serializer = AllowListFastJsonRedisSerializer(listOf("evil.test."))
        val value = OutsideAllowList("ok")
        assertEquals(value, serializer.deserialize(serializer.serialize(value)))
    }

    // ---- allow-list ----

    @Test
    fun allowListMatchesPackagesAndExactClassNamesOnly() {
        val list = RedisDeserializationAllowList()
        assertTrue(list.isAllowed("io.kudos.ms.user.common.account.vo.UserAccountCacheEntry"))
        assertTrue(list.isAllowed("java.util.ArrayList"))
        assertTrue(list.isAllowed("org.springframework.cache.interceptor.SimpleKey"))
        assertFalse(list.isAllowed("org.springframework.cache.interceptor.SimpleKeyGenerator"))
        assertFalse(list.isAllowed("io.kudosx.Evil"))
        assertFalse(list.isAllowed(URI::class.java.name))
        assertFalse(list.isAllowed("java.lang.invoke.SerializedLambda"))
        assertFalse(list.isAllowed("java.lang.reflect.Proxy"))
        assertFalse(list.isAllowed("java.lang.Runtime"))
        // Denied entries name classes exactly, so look-alike names stay readable.
        assertTrue(list.isAllowed("java.lang.RuntimeException"))
        assertTrue(list.isAllowed("java.lang.ThreadLocal"))
    }
}
