package io.kest.ksp

import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSAnnotated

class KestProcessorProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
        KestProcessor(environment.codeGenerator, environment.logger).also(environment.registerProcessorForNewFeatures)
}

/**
 * One processor for the whole framework, so an app only ever adds `ksp("io.kest.framework:processor")`.
 * New packages that need codegen register a [Contributor] below.
 */
class KestProcessor(codegen: CodeGenerator, logger: KSPLogger) : SymbolProcessor {
    private val env = Env(codegen, logger)
    private val contributors: List<Contributor> = listOf(
        ModuleContributor(),       // io.kest.core: @Module, @Injectable, @Controller, routes
        ValidationContributor(),   // io.kest.validation: constraint annotations
        OrmContributor(),          // io.kest.orm: @Entity mappers, @Repository implementations
        TransactionalContributor(),// io.kest.orm: @Transactional wrapper subclasses
        HandlerContributor(),      // io.kest.microservices: @MessagePattern / @EventPattern / @Ctx only in @Handler or @Controller classes
        // OpenApiContributor(), TransformerContributor() ... as those packages arrive
    )

    override fun process(resolver: Resolver): List<KSAnnotated> {
        Features.docs = resolver.getClassDeclarationByName(resolver.getKSNameFromString("io.kest.apidocs.ControllerDoc")) != null
        contributors.forEach { it.process(resolver, env) }
        return emptyList()
    }
}
