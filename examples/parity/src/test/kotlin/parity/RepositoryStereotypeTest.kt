package parity

import io.kest.core.*
import io.kest.orm.Repository
import io.kest.testing.Testing
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** `@Repository` on a class is a stereotype of `@Injectable`: the class is injected into services like any provider. */
@Repository class NoteStore { fun count() = 42 }
@Injectable class NoteService(private val store: NoteStore) { fun count() = store.count() }
@Module(providers = [NoteStore::class, NoteService::class]) class NoteModule

class RepositoryStereotypeTest {
    @Test fun `a class annotated @Repository is injectable into a service`() {
        Testing.createModule<NoteModule> {}.use { app -> assertEquals(42, app.get<NoteService>().count()) }
    }
}
