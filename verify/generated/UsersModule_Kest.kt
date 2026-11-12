package example.users

import io.kest.core.ModuleDescriptor
import io.kest.core.ProviderDef
import io.kest.core.Scope

object UsersModule_Kest : ModuleDescriptor(
    type = example.users.UsersModule::class,
    imports = listOf(example.auth.AuthModule_Kest),
    providers = listOf(
        ProviderDef(type = example.users.UserService::class, binds = listOf(), scope = Scope.SINGLETON) { r -> example.users.UserService(repo = r.get(example.users.UserRepository::class)) },
        ProviderDef(type = example.users.InMemoryUserRepository::class, binds = listOf(example.users.UserRepository::class), scope = Scope.SINGLETON) { r -> example.users.InMemoryUserRepository() },
    ),
    controllers = listOf(
        ProviderDef(type = example.users.UserController::class, binds = listOf(), scope = Scope.SINGLETON, attachments = listOf(io.kest.http.HttpController(basePath = "/users", routes = listOf(
            io.kest.http.RouteDef(method = io.kest.http.HttpMethod.POST, path = "", returnType = kotlin.reflect.typeOf<example.users.UserDto>()) { c, ctx -> (c as example.users.UserController).create(ctx.body<example.users.CreateUserDto>()) },
            io.kest.http.RouteDef(method = io.kest.http.HttpMethod.GET, path = "/{id}", returnType = kotlin.reflect.typeOf<example.users.UserDto>()) { c, ctx -> (c as example.users.UserController).get(ctx.param<kotlin.String>("id")) },
            io.kest.http.RouteDef(method = io.kest.http.HttpMethod.GET, path = "", returnType = kotlin.reflect.typeOf<kotlin.collections.List<example.users.UserDto>>()) { c, ctx -> (c as example.users.UserController).list(ctx.queryOrNull<kotlin.Int>("limit")) },
        )))) { r -> example.users.UserController(users = r.get(example.users.UserService::class)) },
    ),
    exports = listOf(example.users.UserService::class),
    global = false,
)
