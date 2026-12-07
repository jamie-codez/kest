package io.kest.ksp

import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSValueParameter

/**
 * io.kest.microservices: `@MessagePattern` and `@EventPattern` methods, and `@Ctx` / `@Context` parameters, belong only in a class that is
 * `@Handler`, `@Controller` or `@Injectable` (`@Handler` is itself an `@Injectable` stereotype). The build reports every other place,
 * so the mistake is found before the application starts.
 */
class HandlerContributor : Contributor {
    private val allowed = setOf("io.kest.microservices.Handler", "io.kest.core.Controller", "io.kest.core.Injectable")

    override fun process(resolver: Resolver, env: Env) {
        for (name in listOf("io.kest.microservices.MessagePattern", "io.kest.microservices.EventPattern")) {
            for (fn in resolver.getSymbolsWithAnnotation(name).filterIsInstance<KSFunctionDeclaration>()) {
                check(fn, "@${name.substringAfterLast('.')}", env)
            }
        }
        for (name in listOf("io.kest.microservices.Ctx", "io.kest.microservices.Context")) {
            for (p in resolver.getSymbolsWithAnnotation(name).filterIsInstance<KSValueParameter>()) {
                val fn = p.parent as? KSFunctionDeclaration ?: continue
                check(fn, "@${name.substringAfterLast('.')}", env)
            }
        }
    }

    private fun check(fn: KSFunctionDeclaration, what: String, env: Env) {
        val owner = fn.parentDeclaration as? KSClassDeclaration
        val ok = owner != null && owner.annotations.any { it.annotationType.resolve().declaration.qualifiedName?.asString() in allowed }
        if (!ok) env.logger.error("$what on ${fn.simpleName.asString()} is only allowed in a class annotated @Injectable, @Handler or @Controller", fn)
    }
}
