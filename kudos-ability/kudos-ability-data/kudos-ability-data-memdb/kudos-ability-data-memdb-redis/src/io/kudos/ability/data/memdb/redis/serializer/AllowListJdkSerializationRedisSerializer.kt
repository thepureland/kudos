package io.kudos.ability.data.memdb.redis.serializer

import org.springframework.core.ConfigurableObjectInputStream
import org.springframework.core.serializer.Deserializer
import org.springframework.core.serializer.support.DeserializingConverter
import org.springframework.core.serializer.support.SerializingConverter
import org.springframework.data.redis.serializer.JdkSerializationRedisSerializer

/**
 * JDK serialization for Redis values that only reads back the classes a `RedisDeserializationAllowList`
 * admits; any other class in the payload, and any oversized, overly deep or reference-heavy stream,
 * fails the read with a [org.springframework.data.redis.serializer.SerializationException] instead of
 * being instantiated.
 *
 * The written format is plain JDK serialization, identical to [JdkSerializationRedisSerializer], so
 * values written by older nodes stay readable. It stays a [JdkSerializationRedisSerializer] for every
 * place that checks the serializer type.
 *
 * @param extraAllowList entries added to the default allow-list (`io.kudos.`, `java.lang.`, `java.util.`, `java.time.`, `java.math.`, `kotlin.` and `org.springframework.cache.interceptor.SimpleKey`);
 *   an entry ending in `.` is a package prefix, any other entry one class name
 * @param classLoader class loader for resolving classes; null uses the default
 * @author AI: Claude Code
 * @since 1.0.0
 */
class AllowListJdkSerializationRedisSerializer @JvmOverloads constructor(
    extraAllowList: Collection<String> = emptyList(),
    classLoader: ClassLoader? = null,
) : JdkSerializationRedisSerializer(
    SerializingConverter(),
    DeserializingConverter(filteringDeserializer(RedisDeserializationAllowList(extraAllowList), classLoader)),
) {

    private companion object {
        fun filteringDeserializer(allowList: RedisDeserializationAllowList, classLoader: ClassLoader?) =
            Deserializer<Any> { input ->
                ConfigurableObjectInputStream(input, classLoader).run {
                    setObjectInputFilter(allowList.objectInputFilter())
                    readObject()
                }
            }
    }
}
