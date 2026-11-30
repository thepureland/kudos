package io.kudos.ability.data.memdb.redis.serializer

import com.alibaba.fastjson2.JSON
import com.alibaba.fastjson2.JSONReader
import com.alibaba.fastjson2.JSONWriter
import com.alibaba.fastjson2.support.spring.data.redis.GenericFastJsonRedisSerializer
import org.springframework.data.redis.serializer.SerializationException

/**
 * Fastjson2 serialization for Redis values that honours `@type` only for the classes a
 * `RedisDeserializationAllowList` admits.
 *
 * It writes exactly what fastjson2's `GenericFastJsonRedisSerializer` writes (JSON with
 * `WriteClassName`), so values from older nodes stay readable. Reading differs: that serializer turns
 * on `SupportAutoType`, which lets a payload name any class (an allow-list given to its constructor is
 * only consulted first and does not close that path). Here auto-type is off and only the allow-list
 * may resolve a type name, under the stricter fastjson rule of
 * `RedisDeserializationAllowList.isAllowedForJson`. An unlisted `@type` is not materialized: at the top
 * level or nested, the value is read as a plain `JSONObject` instead, so a caller expecting a specific
 * type gets a cast failure rather than the planted object.
 *
 * Only fastjson2's spring5 `GenericFastJsonRedisSerializer` is replaced by configuration
 * ([io.kudos.ability.data.memdb.redis.init.properties.RedisExtProperties]); other JSON serializers
 * configured by class name are not covered.
 *
 * It subclasses `GenericFastJsonRedisSerializer` (overriding both directions, so none of its own
 * configuration is used) only so that code checking for that type keeps working.
 *
 * @param extraAllowList entries added to the default allow-list (`io.kudos.`, `java.lang.`, `java.util.`, `java.time.`, `java.math.`, `kotlin.` and `org.springframework.cache.interceptor.SimpleKey`);
 *   an entry ending in `.` is a package prefix, any other entry one class name
 * @author AI: Claude Code
 * @since 1.0.0
 */
class AllowListFastJsonRedisSerializer @JvmOverloads constructor(
    extraAllowList: Collection<String> = emptyList(),
) : GenericFastJsonRedisSerializer() {

    private val allowList = RedisDeserializationAllowList(extraAllowList)

    private val autoTypeHandler = JSONReader.AutoTypeBeforeHandler { typeName, _, _ ->
        if (allowList.isAllowed(typeName)) loadClass(typeName)?.takeIf(allowList::isAllowedForJson) else null
    }

    override fun serialize(value: Any?): ByteArray =
        if (value == null) ByteArray(0)
        else try {
            JSON.toJSONBytes(value, JSONWriter.Feature.WriteClassName)
        } catch (e: Exception) {
            throw SerializationException("Could not serialize: ${e.message}", e)
        }

    override fun deserialize(bytes: ByteArray?): Any? {
        if (bytes == null || bytes.isEmpty()) return null
        return try {
            JSON.parseObject<Any>(bytes, Any::class.java, autoTypeHandler)
        } catch (e: Exception) {
            throw SerializationException("Could not deserialize: ${e.message}", e)
        }
    }

    private fun loadClass(name: String): Class<*>? =
        try {
            Class.forName(name, false, Thread.currentThread().contextClassLoader ?: javaClass.classLoader)
        } catch (_: ClassNotFoundException) {
            null
        }
}
