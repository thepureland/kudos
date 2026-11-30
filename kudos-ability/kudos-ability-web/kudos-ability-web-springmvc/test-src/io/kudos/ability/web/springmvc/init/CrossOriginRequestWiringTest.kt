package io.kudos.ability.web.springmvc.init

import io.kudos.ability.web.springmvc.filter.CrossOriginRequestFilter
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource
import org.springframework.core.io.UrlResource
import org.springframework.session.web.http.SessionRepositoryFilter
import tools.jackson.databind.ObjectMapper
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Wiring of the cross-site request protection: the filter is registered ahead of the session filter, and
 * the module's bundled YAML switches it on and sets the session cookie to `SameSite=Lax` / `HttpOnly`.
 * Applications override these through their own configuration, which outranks this bundled file.
 *
 * @author AI: Claude Code
 * @since 1.0.0
 */
internal class CrossOriginRequestWiringTest {

    /** The shipped file; test-resources carries its own copy under the same name, which shadows it. */
    private fun bundledYaml(): Properties {
        val shipped = javaClass.classLoader.getResources("kudos-ability-web-springmvc.yml").toList()
            .single { "/resources/test/" !in it.path && "/test-resources/" !in it.path }
        return YamlPropertiesFactoryBean().apply { setResources(UrlResource(shipped)) }.getObject()!!
    }

    @Test
    fun filterIsRegisteredBeforeTheSessionIsLoaded() {
        val configuration = SpringMvcAutoConfiguration(SpringMvcProperties(), NoMapper)
        val registration = configuration.crossOriginRequestFilterRegistration()
        assertIs<CrossOriginRequestFilter>(registration.filter)
        assertEquals(SessionRepositoryFilter.DEFAULT_ORDER - 1, registration.order)
        assertTrue(registration.urlPatterns.contains("/*"))
    }

    @Test
    fun bundledYamlEnablesProtectionAndHardensTheSessionCookie() {
        val yaml = bundledYaml()
        assertEquals("lax", yaml.getProperty("server.servlet.session.cookie.same-site"))
        assertEquals("true", yaml.getProperty("server.servlet.session.cookie.http-only"))

        val source = MapConfigurationPropertySource(yaml.stringPropertyNames().associateWith(yaml::getProperty))
        val bound = Binder(source).bind("kudos.ability.web.springmvc", SpringMvcProperties::class.java).get()
        assertTrue(bound.csrf.enabled)
        assertEquals(false, bound.csrf.rejectMissingOrigin)
        assertEquals(emptyList(), bound.csrf.allowedOrigins)
    }

    private object NoMapper : ObjectProvider<ObjectMapper> {
        override fun getObject(): ObjectMapper = error("not needed")
        override fun getObject(vararg args: Any?): ObjectMapper = getObject()
        override fun getIfAvailable(): ObjectMapper? = null
        override fun getIfUnique(): ObjectMapper? = null
    }
}
