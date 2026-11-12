package example.auth

import io.kest.core.Injectable
import io.kest.core.Module

@Injectable
class TokenService {
    fun issue(userId: String): String = "tok_${userId.reversed()}"
}

@Module(providers = [TokenService::class], exports = [TokenService::class])
class AuthModule
