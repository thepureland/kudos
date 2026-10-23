package io.kudos.ability.security.enforcement.aop

import io.kudos.ability.security.enforcement.annotation.RequiresPermission
import io.kudos.ability.security.enforcement.init.properties.EnforcementProperties
import io.kudos.ability.security.enforcement.port.IAuthzDecisionProvider
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

internal class RequiresPermissionAspectTest {

    @Test
    fun `JDK proxy enforces permission declared on implementation method`() {
        val target = MethodSecuredOperation()
        val proxy = proxy(target, permitted = false)

        assertFailsWith<PermissionDeniedException> { proxy.execute() }
        assertFalse(target.executed)
    }

    @Test
    fun `JDK proxy enforces permission declared on implementation class`() {
        val target = ClassSecuredOperation()
        val proxy = proxy(target, permitted = false)

        assertFailsWith<PermissionDeniedException> { proxy.execute() }
        assertFalse(target.executed)
    }

    @Test
    fun `JDK proxy permits authorized implementation method`() {
        assertEquals("done", proxy(MethodSecuredOperation(), permitted = true).execute())
    }

    private fun proxy(target: Operation, permitted: Boolean): Operation {
        val decisions = object : IAuthzDecisionProvider {
            override fun hasSubject() = true
            override fun isPermitted(permissionCode: String, context: Map<String, Any?>): Boolean {
                assertEquals("demo:operation:execute", permissionCode)
                return permitted
            }
        }
        return AspectJProxyFactory(target).apply {
            isProxyTargetClass = false
            addAspect(RequiresPermissionAspect(decisions, EnforcementProperties().apply { shadowMode = false }))
        }.getProxy()
    }

    interface Operation { fun execute(): String }

    class MethodSecuredOperation : Operation {
        var executed = false
        @RequiresPermission("demo:operation:execute")
        override fun execute(): String { executed = true; return "done" }
    }

    @RequiresPermission("demo:operation:execute")
    class ClassSecuredOperation : Operation {
        var executed = false
        override fun execute(): String { executed = true; return "done" }
    }
}
