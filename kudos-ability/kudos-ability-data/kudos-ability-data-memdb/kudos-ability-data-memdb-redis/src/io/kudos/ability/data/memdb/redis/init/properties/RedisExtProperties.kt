package io.kudos.ability.data.memdb.redis.init.properties

import com.alibaba.fastjson2.support.spring.data.redis.GenericFastJsonRedisSerializer
import io.kudos.ability.data.memdb.redis.RedisSerializerEnum
import io.kudos.ability.data.memdb.redis.serializer.AllowListFastJsonRedisSerializer
import io.kudos.ability.data.memdb.redis.serializer.AllowListJdkSerializationRedisSerializer
import org.springframework.beans.BeanUtils
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties
import org.springframework.data.redis.serializer.JdkSerializationRedisSerializer
import org.springframework.data.redis.serializer.RedisSerializer
import org.springframework.data.redis.serializer.StringRedisSerializer
import java.time.Duration

/**
 * Extended configuration for a single Redis instance. Extends Spring Boot's [DataRedisProperties] (which provides
 * host / port / database / password / cluster / ssl, etc.) and layers on top:
 *  - Four serializer choices ([keySerializer] / [hashkeySerializer] / [valueSerializer] / [hashvalueSerializer]).
 *  - Apache commons-pool2 connection pool parameters ([maxIdle] / [minIdle] / [maxActive] / [maxWait]).
 *  - The Lettuce read preference ([readFrom]).
 *
 * Serializer field values are either [RedisSerializerEnum.type] literals or the fully-qualified class name of a
 * `RedisSerializer` implementation with a public no-arg constructor; anything else throws at startup.
 *
 * The JDK and fastjson serializers are built as their allow-list variants
 * ([AllowListJdkSerializationRedisSerializer], [AllowListFastJsonRedisSerializer]): values read back may
 * only be of the classes the deserialization allow-list admits, widened per instance by
 * [deserializationAllowList].
 *
 * @author K
 * @author AI: Codex
 * @author AI: Claude Code
 * @since 1.0.0
 */
class RedisExtProperties : DataRedisProperties() {
    /** Key serializer type; defaults to [RedisSerializerEnum.STRING]. */
    var keySerializer: String? = RedisSerializerEnum.STRING.type

    /** Hash field serializer type; defaults to [RedisSerializerEnum.JDK]. */
    var hashkeySerializer: String? = RedisSerializerEnum.JDK.type

    /** Value serializer type; defaults to [RedisSerializerEnum.JDK]. */
    var valueSerializer: String? = RedisSerializerEnum.JDK.type

    /** Hash value serializer type; defaults to [RedisSerializerEnum.JDK]. */
    var hashvalueSerializer: String? = RedisSerializerEnum.JDK.type

    /**
     * Extra classes this instance's values may be read back as, on top of the default allow-list
     * (`io.kudos.`, `java.lang.`, `java.util.`, `java.time.`, `java.math.`, `kotlin.` and `org.springframework.cache.interceptor.SimpleKey`). An entry ending in `.` is a package prefix, any other entry one class name.
     * Applies to the JDK and fastjson serializers; anything else in a stored value fails the read.
     */
    var deserializationAllowList: List<String> = emptyList()

    /** Maximum number of idle connections in the pool. */
    var maxIdle: Int = 8

    /**
     * Target for the minimum number of idle connections to maintain in the pool. This
     * setting only has an effect if both it and time between eviction runs are
     * positive.
     */
    var minIdle: Int = 0

    /**
     * Maximum number of connections that can be allocated by the pool at a given
     * time. Use a negative value for no limit.
     */
    var maxActive: Int = 8

    /**
     * Maximum amount of time a connection allocation should block before throwing an
     * exception when the pool is exhausted. Use a negative value to block
     * indefinitely.
     */
    var maxWait: Duration? = Duration.ofMillis(-1)

    /**
     * Lettuce read preference, as understood by `io.lettuce.core.ReadFrom.valueOf` ("master",
     * "masterPreferred", "replica", "replicaPreferred", "nearest", "any", ...). Only meaningful for
     * cluster / replicated setups. Defaults to "replicaPreferred"; set "master" when reads must
     * never observe replication lag.
     */
    var readFrom: String = "replicaPreferred"

    /** Resolves the [valueSerializer] configuration into an instance ready to attach to a RedisTemplate. */
    fun valueSerializer(): RedisSerializer<*> {
        return getSerializerByType(this.valueSerializer)
    }

    /** Resolves the [hashvalueSerializer]. */
    fun hashvalueSerializer(): RedisSerializer<*> {
        return getSerializerByType(this.hashvalueSerializer)
    }

    /** Resolves the [keySerializer]. */
    fun keySerializer(): RedisSerializer<*> {
        return getSerializerByType(this.keySerializer)
    }

    /** Resolves the [hashkeySerializer]. */
    fun hashkeySerializer(): RedisSerializer<*> {
        return getSerializerByType(this.hashkeySerializer)
    }

    /**
     * Instantiates the corresponding serializer by the literal [type].
     * Special handling: [StringRedisSerializer] does not go through `instantiateClass`; the singleton `UTF_8` instance is reused.
     * A [type] that is not an enum literal is treated as a fully-qualified `RedisSerializer` class name, so new
     * serializers (Kryo, custom JSON, ...) can be plugged in via configuration without touching the enum.
     * Unrecognized types throw immediately (failing at startup is preferable to an unexpected runtime error).
     */
    private fun getSerializerByType(type: String?): RedisSerializer<*> {
        val serializerClazz = RedisSerializerEnum.ofEnum(type)?.serializerClazz ?: resolveSerializerClass(type)
        if (serializerClazz == StringRedisSerializer::class.java) {
            return StringRedisSerializer.UTF_8
        }
        // Both readers would otherwise build whatever class a stored value names (H6, 2026-11-30 review).
        if (serializerClazz == JdkSerializationRedisSerializer::class.java) {
            return AllowListJdkSerializationRedisSerializer(deserializationAllowList)
        }
        if (serializerClazz == GenericFastJsonRedisSerializer::class.java) {
            return AllowListFastJsonRedisSerializer(deserializationAllowList)
        }
        return BeanUtils.instantiateClass(serializerClazz)
    }

    /** Resolves [type] as a fully-qualified class name; throws with the valid enum literals when that fails too. */
    private fun resolveSerializerClass(type: String?): Class<out RedisSerializer<*>> {
        val clazz = type?.let {
            try {
                Class.forName(it)
            } catch (_: ClassNotFoundException) {
                null
            }
        } ?: throw RuntimeException(
            "The specified redisSerializer [$type] is neither a RedisSerializerEnum literal " +
                    "(valid values: ${RedisSerializerEnum.entries.joinToString { it.type }}) " +
                    "nor a loadable fully-qualified RedisSerializer class name!"
        )
        if (!RedisSerializer::class.java.isAssignableFrom(clazz)) {
            throw RuntimeException("The specified redisSerializer class [$type] does not implement RedisSerializer!")
        }
        @Suppress("UNCHECKED_CAST")
        return clazz as Class<out RedisSerializer<*>>
    }
}
