package io.kudos.ability.data.memdb.redis.init.properties

import evil.test.OutsideAllowList
import io.kudos.ability.data.memdb.redis.serializer.AllowListFastJsonRedisSerializer
import io.kudos.ability.data.memdb.redis.serializer.AllowListJdkSerializationRedisSerializer
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource
import org.springframework.data.redis.serializer.JdkSerializationRedisSerializer
import org.springframework.data.redis.serializer.RedisSerializer
import org.springframework.data.redis.serializer.SerializationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/**
 * Pure unit test that configured JDK and fastjson serializers are built as their allow-list variants,
 * and that `deserialization-allow-list` binds from configuration and widens what they read back.
 *
 * @author AI: Claude Code
 * @since 1.0.0
 */
internal class RedisExtPropertiesAllowListTest {

    private fun bind(values: Map<String, String>): RedisExtProperties =
        Binder(MapConfigurationPropertySource(values))
            .bind("redis", Bindable.ofInstance(RedisExtProperties()))
            .get()

    @Test
    fun jdkAndFastjsonAreBuiltAsAllowListVariants() {
        val props = bind(mapOf("redis.value-serializer" to "jdk", "redis.hashvalue-serializer" to "fastjson"))
        assertIs<AllowListJdkSerializationRedisSerializer>(props.valueSerializer())
        assertIs<AllowListJdkSerializationRedisSerializer>(props.hashkeySerializer())
        assertIs<AllowListFastJsonRedisSerializer>(props.hashvalueSerializer())
        props.valueSerializer = JdkSerializationRedisSerializer::class.java.name
        assertIs<AllowListJdkSerializationRedisSerializer>(props.valueSerializer())
    }

    @Test
    fun allowListBindsFromConfigurationAndReachesTheSerializers() {
        val value = OutsideAllowList("ok")
        val bytes = JdkSerializationRedisSerializer().serialize(value)
        val strict = bind(mapOf("redis.value-serializer" to "jdk"))
        assertFailsWith<SerializationException> { strict.valueSerializer().deserialize(bytes) }

        val widened = bind(
            mapOf(
                "redis.value-serializer" to "jdk",
                "redis.hashvalue-serializer" to "fastjson",
                "redis.deserialization-allow-list[0]" to "evil.test.",
            ),
        )
        assertEquals(listOf("evil.test."), widened.deserializationAllowList)
        assertEquals(value, widened.valueSerializer().deserialize(bytes))
        @Suppress("UNCHECKED_CAST")
        val json = widened.hashvalueSerializer() as RedisSerializer<Any>
        assertEquals(value, json.deserialize(json.serialize(value)))
    }
}
