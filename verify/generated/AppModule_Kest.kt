package example

import io.kest.core.ModuleDescriptor

object AppModule_Kest : ModuleDescriptor(
    type = example.AppModule::class,
    imports = listOf(example.users.UsersModule_Kest, example.auth.AuthModule_Kest, io.kest.json.kotlinx.KotlinxJsonModule_Kest, io.kest.validation.ValidationModule_Kest),
    providers = listOf(),
    controllers = listOf(),
    exports = listOf(),
    global = false,
)
