package io.kudos.ability.data.memdb.redis

import com.alibaba.fastjson2.support.spring.data.redis.GenericFastJsonRedisSerializer
import org.springframework.data.redis.serializer.JdkSerializationRedisSerializer
import org.springframework.data.redis.serializer.RedisSerializer
import org.springframework.data.redis.serializer.StringRedisSerializer


/**
 * Redis serializer dictionary. When configuring fields such as
 * `kudos.ability.data.redis.redis-map.<name>.key-serializer`, fill in the [type] literal of this enum.
 * At runtime, [RedisExtProperties.getSerializerByType] reflectively constructs the corresponding [RedisSerializer].
 *
 * Currently supported:
 *  - [STRING] — UTF-8 string serialization
 *  - [JDK] — Native Java `Serializable`; compact binary but strongly coupled across service versions
 *  - [FASTJSON] — Fastjson2 JSON serialization; highly readable and cross-language friendly
 *
 * [JDK] and [FASTJSON] name the serializer families; [RedisExtProperties.getSerializerByType] builds
 * them as their allow-list variants, which only read back the classes `RedisDeserializationAllowList`
 * admits.
 *
 * To add a new serializer, either add an enum value here, or simply configure the fully-qualified
 * class name of any `RedisSerializer` implementation with a public no-arg constructor —
 * `getSerializerByType` falls back to `Class.forName` for non-enum literals.
 *
 * @author K
 * @author AI: Codex
 * @author AI: Claude Code
 * @since 1.0.0
 */
enum class RedisSerializerEnum(
    /** Literal identifier used in yml configuration. */
    val type: String,
    /** Corresponding Spring Data Redis serializer type. */
    val serializerClazz: Class<out RedisSerializer<*>>
) {

    /** UTF-8 string serializer. */
    STRING("string", StringRedisSerializer::class.java),

    /** JDK serializer (requires the object to implement `Serializable`). */
    JDK("jdk", JdkSerializationRedisSerializer::class.java),

    /** Fastjson2 JSON serializer; recommended for data shared across services. */
    FASTJSON("fastjson", GenericFastJsonRedisSerializer::class.java);

    companion object {
        /**
         * Looks up the enum by the [type] literal; returns null if no match is found.
         */
        fun ofEnum(type: String?): RedisSerializerEnum? = entries.find { it.type == type }
    }
}
