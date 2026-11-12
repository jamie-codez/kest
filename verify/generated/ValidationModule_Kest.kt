package io.kest.validation

import io.kest.core.ModuleDescriptor
import io.kest.core.ProviderDef
import io.kest.core.Scope

object ValidationModule_Kest : ModuleDescriptor(
    type = io.kest.validation.ValidationModule::class,
    imports = listOf(),
    providers = listOf(
        ProviderDef(type = io.kest.validation.ValidationPipe::class, binds = listOf(), scope = Scope.SINGLETON) { r -> io.kest.validation.ValidationPipe() },
    ),
    controllers = listOf(),
    exports = listOf(io.kest.validation.ValidationPipe::class),
    global = false,
)
