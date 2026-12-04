package ms

import io.kest.microservices.Handler

import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.http.NotFoundException
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.EventPattern
import io.kest.microservices.MessageContext
import io.kest.microservices.MessagePattern
import java.util.Collections

class UserCreated(val id: String = "", val name: String = "")
class Profile(val id: Int = 0, val name: String = "")

@Handler
class Calculator {
    companion object { val received: MutableList<String> = Collections.synchronizedList(ArrayList()) }

    @MessagePattern("sum") fun sum(numbers: List<Int>): Int = numbers.sum()
    @MessagePattern("greet") fun greet(name: String, ctx: MessageContext): String = "hello $name via ${ctx.transport}"
    @MessagePattern("profile") fun profile(id: Int): Profile = Profile(id, "user$id")
    @MessagePattern("ping") fun ping(): String = "pong"
    @MessagePattern("fail") fun fail(): String = throw NotFoundException("no such thing")
    @MessagePattern("boom") fun boom(): String = throw IllegalStateException("secret internal detail")
    @MessagePattern("slow") fun slow(): String { Thread.sleep(1500); return "late" }
    @EventPattern("user.created") fun onUser(e: UserCreated) { received += "${e.id}:${e.name}" }
}

@Module(imports = [JacksonJsonModule::class], providers = [Calculator::class])
class ServiceModule
