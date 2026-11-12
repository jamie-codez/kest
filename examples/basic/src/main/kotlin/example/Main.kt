package example

import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.http
import io.kest.http.jdk.JdkHttpAdapter
import io.kest.json.kotlinx.KotlinxJsonModule   // swap for JacksonJsonModule to use Jackson
import io.kest.validation.ValidationModule
import io.kest.validation.ValidationPipe
import example.auth.AuthModule
import example.users.UsersModule

@Module(imports = [UsersModule::class, AuthModule::class, KotlinxJsonModule::class, ValidationModule::class])
class AppModule

fun main(args: Array<String>) {
    val app = Kest.run<AppModule>(args)
    app.http(JdkHttpAdapter(port = System.getenv("PORT")?.toInt() ?: 8080)) {
        usePipes(ValidationPipe::class)   // NestJS: app.useGlobalPipes(new ValidationPipe())
    }
    Thread.currentThread().join()   // keep serving; the JDK server threads are daemon threads
}
