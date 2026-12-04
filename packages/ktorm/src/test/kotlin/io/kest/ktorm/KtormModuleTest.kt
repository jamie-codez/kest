package io.kest.ktorm

import io.kest.core.Kest
import io.kest.core.Module
import org.junit.jupiter.api.Test
import org.ktorm.database.Database
import org.ktorm.dsl.*
import org.ktorm.schema.Table
import org.ktorm.schema.int
import org.ktorm.schema.varchar
import kotlin.test.assertEquals

object Notes : Table<Nothing>("notes") {
    val id = int("id").primaryKey()
    val text = varchar("text")
}

@Module(imports = [KtormModule::class])
class NotesModule

class KtormModuleTest {
    @Test fun `the module injects a working database, and transactions roll back`() {
        val app = Kest.create<NotesModule> { import(KtormModule.register { url = "jdbc:h2:mem:notes-test;DB_CLOSE_DELAY=-1" }) }
        try {
            val db = app.get(Database::class)
            db.useConnection { it.createStatement().execute("create table if not exists notes(id int primary key, text varchar(100))") }
            db.insert(Notes) { set(it.id, 1); set(it.text, "kept") }
            runCatching { db.useTransaction { db.insert(Notes) { set(it.id, 2); set(it.text, "lost") }; error("roll back") } }
            assertEquals(listOf("kept"), db.from(Notes).select(Notes.text).map { it[Notes.text] })
        } finally { app.close() }
    }
}
