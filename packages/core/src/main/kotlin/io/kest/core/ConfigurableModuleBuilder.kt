package io.kest.core

import kotlin.reflect.KClass

/**
 * NestJS `ConfigurableModuleBuilder`: generates the options token and the two ways to configure a module, so a module that
 * takes options does not write its `forRoot` plumbing by hand.
 *
 * ```kotlin
 * data class MailOptions(val from: String)
 *
 * @Module class MailModule {
 *     companion object {
 *         private val builder = ConfigurableModuleBuilder(MailModule::class, MailOptions::class)
 *         val OPTIONS = builder.optionsToken                       // NestJS MODULE_OPTIONS_TOKEN
 *         fun forRoot(options: MailOptions) = builder.register(options)
 *         fun forRootAsync(factory: suspend (Resolver) -> MailOptions) = builder.registerAsync(factory = factory)
 *     }
 * }
 * ```
 *
 * [register] takes the options as a value, [registerAsync] builds them from the container (and may suspend), the same two shapes as
 * NestJS `register` and `registerAsync`. Both return a [DynamicModule] of [module]: calling them twice gives two modules, as with `forRoot`.
 * The options are read from the container with [optionsToken], so the module's own providers can inject them.
 *
 * @param optionsName the name of the token. The default is `<Module>.OPTIONS`; give another when two modules share an options type.
 */
class ConfigurableModuleBuilder<O : Any>(
    private val module: KClass<*>,
    optionsType: KClass<O>,
    optionsName: String = "${module.simpleName}.OPTIONS",
) {
    /** NestJS `MODULE_OPTIONS_TOKEN`: the options registered by [register] or [registerAsync], injectable by the module's providers. */
    val optionsToken: Token<O> = Token(optionsName)

    /** The module with [options] as its configuration. [global] follows [DynamicModule]: its providers are visible to every module. */
    @JvmOverloads
    fun register(options: O, global: Boolean = true, configure: DynamicModule.Builder.() -> Unit = {}): DynamicModule =
        DynamicModule.create(module) {
            this.global = global
            provide(optionsToken) { options }
            configure()
        }

    /**
     * The module whose options are built from the container, such as `factory = { r -> MailOptions(r.get(ConfigService::class).getOrThrow("mail.from")) }`.
     * The factory may suspend, and startup waits for it. Injected providers are the same as for [register].
     */
    @JvmOverloads
    fun registerAsync(global: Boolean = true, configure: DynamicModule.Builder.() -> Unit = {}, factory: suspend (Resolver) -> O): DynamicModule =
        DynamicModule.create(module) {
            this.global = global
            provideAsync(optionsToken, factory)
            configure()
        }
}
