package io.kudos.ability.security.enforcement.aop

import io.kudos.ability.security.enforcement.annotation.RequiresPermission
import io.kudos.ability.security.enforcement.init.properties.EnforcementProperties
import io.kudos.ability.security.enforcement.port.IAuthzDecisionProvider
import io.kudos.base.logger.LogFactory
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.annotation.Around
import org.aspectj.lang.annotation.Aspect
import org.aspectj.lang.reflect.MethodSignature
import org.springframework.aop.support.AopUtils
import org.springframework.core.annotation.AnnotatedElementUtils


/**
 * Enforces [RequiresPermission] on method entry.
 *
 * The method annotation is looked up first and the declaring class second, so a class-level
 * requirement acts as a default that any method may tighten.
 *
 * Shadow mode is honoured here exactly as in the URL filter — an adoption that is half enforced and
 * half observed would be worse than either.
 *
 * @author K
 * @author AI: Claude
 * @since 1.0.0
 */
@Aspect
open class RequiresPermissionAspect(
    private val decisionProvider: IAuthzDecisionProvider,
    private val properties: EnforcementProperties,
) {

    private val log = LogFactory.getLog(this::class)

    @Around("@annotation(io.kudos.ability.security.enforcement.annotation.RequiresPermission) || " +
        "@within(io.kudos.ability.security.enforcement.annotation.RequiresPermission)")
    open fun enforce(joinPoint: ProceedingJoinPoint): Any? {
        val signatureMethod = (joinPoint.signature as MethodSignature).method
        val targetClass = joinPoint.target?.javaClass ?: signatureMethod.declaringClass
        // JDK proxies expose the interface method in the join point. The permission declaration
        // normally lives on the implementation; looking only at the signature silently skips it.
        val method = AopUtils.getMostSpecificMethod(signatureMethod, targetClass)
        val required = AnnotatedElementUtils.findMergedAnnotation(method, RequiresPermission::class.java)
            ?: AnnotatedElementUtils.findMergedAnnotation(signatureMethod, RequiresPermission::class.java)
            ?: AnnotatedElementUtils.findMergedAnnotation(targetClass, RequiresPermission::class.java)
            ?: return joinPoint.proceed()

        val code = required.value
        if (!decisionProvider.hasSubject()) {
            return refuseOrProceed(joinPoint, "no authenticated subject for ${method.name}, which requires ${code}")
        }
        if (!decisionProvider.isPermitted(code)) {
            return refuseOrProceed(joinPoint, "subject lacks ${code} required by ${method.declaringClass.simpleName}.${method.name}")
        }
        return joinPoint.proceed()
    }

    private fun refuseOrProceed(joinPoint: ProceedingJoinPoint, reason: String): Any? {
        if (properties.shadowMode) {
            log.warn("[permission-enforcement][shadow] would deny: ${reason}")
            return joinPoint.proceed()
        }
        throw PermissionDeniedException(reason)
    }
}


/**
 * Thrown when a [RequiresPermission] check fails outside an HTTP exchange, where there is no status
 * code to write. Applications map it to their own error contract.
 *
 * @author K
 * @author AI: Claude
 * @since 1.0.0
 */
class PermissionDeniedException(message: String) : RuntimeException(message)
