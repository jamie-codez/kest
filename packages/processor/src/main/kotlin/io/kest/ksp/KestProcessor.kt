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
    // @MappedType writes classes that other contributors refer to, so when it writes any, the rest waits for the next round (see process)
    private val mapped = MappedTypesContributor()
    private var fullRound = false
    private val contributors: List<Contributor> = listOf(
        ModuleContributor(),       // io.kest.core: @Module, @Injectable, @Controller, routes
        ValidationContributor(),   // io.kest.validation: constraint annotations
        OrmContributor(),          // io.kest.orm: @Entity mappers, @Repository implementations
        TransactionalContributor(),// io.kest.orm: @Transactional wrapper subclasses
        HandlerContributor(),      // io.kest.microservices: @MessagePattern / @EventPattern / @Ctx only in @Injectable, @Handler or @Controller classes
        // OpenApiContributor(), TransformerContributor() ... as those packages arrive
        NativeImageContributor(),  // GraalVM reflect-config for the lookups above and the handler DTOs. Must stay last: it reads what the others wrote.
    )

    override fun process(resolver: Resolver): List<KSAnnotated> {
        Features.docs = resolver.getClassDeclarationByName(resolver.getKSNameFromString("io.kest.apidocs.ControllerDoc")) != null
        // the classes just written are not visible to this round's other contributors: they wait for the next round, which sees every file
        if (mapped.run(resolver, env)) { fullRound = true; return emptyList() }
        val view = if (fullRound) FullRoundResolver(resolver) else resolver
        fullRound = false
        env.deferred.clear()
        contributors.forEach { it.process(view, env) }
        // what could not be written yet (unresolved types) is presented again next round
        return env.deferred.toList()
    }

    /**
     * KSP calls this once it has stopped running rounds. A module still waiting here will never get its descriptor in this build, so say
     * so and fail the build, instead of letting the app start without it and fail at run time with "No generated descriptor".
     */
    override fun finish() {
        env.waiting.forEach { (fqn, waiting) ->
            env.logger.error("@Module $fqn has no descriptor: ${waiting.second}. KSP stopped without resolving it; the type must be on the compile classpath and generated before this module's round.", waiting.first)
        }
    }
}
