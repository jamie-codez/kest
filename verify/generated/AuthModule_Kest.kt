// Mimics exactly what kest-processor emits. Used only for offline verification (no KSP available here).
package example.auth

import io.kest.core.ModuleDescriptor
import io.kest.core.ProviderDef
import io.kest.core.Scope

object AuthModule_Kest : ModuleDescriptor(
    type = example.auth.AuthModule::class,
    imports = listOf(),
    providers = listOf(
        ProviderDef(type = example.auth.TokenService::class, binds = listOf(), scope = Scope.SINGLETON) { r -> example.auth.TokenService() },
    ),
    controllers = listOf(),
    exports = listOf(example.auth.TokenService::class),
    global = false,
)
