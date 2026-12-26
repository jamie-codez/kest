package io.kest.ksp

import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver

class Env(val codegen: CodeGenerator, val logger: KSPLogger) {
    /**
     * Binary names of the generated objects the runtime finds by name (`<Module>_Kest`, `<Class>_Validator`, `<Entity>_Entity`).
     * Contributors add theirs as they write them; [NativeImageContributor] registers them for GraalVM, which cannot see a name-based lookup.
     */
    val generatedLookups = LinkedHashSet<String>()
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
