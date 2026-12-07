package store

import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.ConfigurableModule
import io.kest.core.Module
import io.kest.orm.OrmModule
import io.kest.orm.repositoryToken
import io.kest.orm.sql.Repository
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import kotlin.test.assertSame

// NestJS TypeOrmModule.forFeature([User]): the repository is registered under repositoryToken(User::class), and @InjectRepository uses it.

@Injectable class GadgetFeatureService(@io.kest.orm.InjectRepository(Gadget::class) val repo: Repository<Gadget>)

// an annotation cannot call forFeature, so the call sits in a configurable module, as with ConfigModule and ClientsModule
@Module object GadgetRepositories : ConfigurableModule {
    override fun definition() = OrmModule.forFeature(Gadget::class)
}

@Module(imports = [GadgetRepositories::class], providers = [GadgetFeatureService::class])
class GadgetFeatureModule

class ForFeatureTest {
    @Test fun `forFeature registers the repository under its token, and @InjectRepository takes it from there`() {
        val fake = Proxy.newProxyInstance(Repository::class.java.classLoader, arrayOf(Repository::class.java)) { _, _, _ -> null } as Repository<Gadget>
        val app = Kest.create<GadgetFeatureModule> { override(repositoryToken(Gadget::class), fake) }
        try {
            assertSame(fake, app.get(GadgetFeatureService::class).repo, "the injected repository is the one registered under the token")
        } finally { app.close() }
    }
}
