package io.kest.json.kotlinx

import io.kest.core.ModuleDescriptor
import io.kest.core.ProviderDef
import io.kest.core.Scope

object KotlinxJsonModule_Kest : ModuleDescriptor(
    type = io.kest.json.kotlinx.KotlinxJsonModule::class,
    imports = listOf(),
    providers = listOf(
        ProviderDef(type = io.kest.json.kotlinx.KotlinxCodec::class, binds = listOf(io.kest.http.Codec::class), scope = Scope.SINGLETON) { r -> io.kest.json.kotlinx.KotlinxCodec() },
    ),
    controllers = listOf(),
    exports = listOf(io.kest.http.Codec::class),
    global = false,
)
