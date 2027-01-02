package io.kest.ksp

import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSAnnotated

class Env(val codegen: CodeGenerator, val logger: KSPLogger) {
    /**
     * Binary names of the generated objects the runtime finds by name (`<Module>_Kest`, `<Class>_Validator`, `<Entity>_Entity`).
     * Contributors add theirs as they write them; [NativeImageContributor] registers them for GraalVM, which cannot see a name-based lookup.
     */
    val generatedLookups = LinkedHashSet<String>()

    /**
     * Symbols a contributor could not write this round, because a type they use was still unresolved (KSP's `validate()` is false).
     * [KestProcessor] returns them, so KSP presents them again in the next round, once the types exist, instead of writing code that
     * names an error type. Cleared at the start of every round.
     */
    val deferred = ArrayList<KSAnnotated>()

    /**
     * Deferred modules that are still not written, keyed by qualified name, with the reason. KSP presents a deferred symbol again only
     * in a later round. In a failing CI build of `platform-tests` two rounds ran, both deferred the module, and no third
     * round followed, so the descriptor was never written. [KestProcessor.finish] reports what is still waiting, instead of leaving a
     * descriptor out without a word.
     */
    val waiting = LinkedHashMap<String, Pair<KSAnnotated, String>>()
}

/**
 * The extension point of the Kest processor. Every package that needs build-time code generation
 * (modules and routes, validators, ORM entity metadata, OpenAPI schemas, ...) contributes one.
 * Contributors match annotations by fully-qualified NAME, so the processor never depends on the packages it serves.
 * To add one: implement this, then list it in [KestProcessor].
 */
interface Contributor {
    fun process(resolver: Resolver, env: Env)
}
