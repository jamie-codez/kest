package io.kest.ktorm;

import io.kest.core.Container;
import io.kest.core.Kest;
import kotlin.Unit;
import org.junit.jupiter.api.Test;
import org.ktorm.database.Database;
import org.ktorm.dsl.AssignmentsBuilder;
import org.ktorm.dsl.DmlKt;
import org.ktorm.dsl.QueryKt;
import org.ktorm.dsl.QuerySourceKt;
import org.ktorm.dsl.Query;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The Java example on the Ktorm docs page. Ktorm is written for Kotlin: its DSL is inline, reified and receiver-based, so from Java
 * every call goes through a Kotlin file facade (`DmlKt`, `QueryKt`) and a lambda that returns `Unit.INSTANCE`. It works, and the test
 * proves it, but it is not how Ktorm is meant to be used. Java projects should use the Kest repositories, or mix Kotlin in for Ktorm.
 */
public class KtormJavaTest {
    @Test
    public void javaInsertsAndReadsThroughKtormAndTheKestModule() {
        Container app = Kest.create(NotesModule.class, o -> o.importModules(KtormModule.register(options -> {
            options.setUrl("jdbc:h2:mem:java-ktorm;DB_CLOSE_DELAY=-1");
            options.setUser("sa");
            options.setPassword("");
        })));
        try {
            Database db = app.get(Database.class);
            db.useConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("create table if not exists notes(id int primary key, text varchar(100))");
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
                return Unit.INSTANCE;
            });

            DmlKt.insert(db, Notes.INSTANCE, (AssignmentsBuilder b, Notes t) -> {
                b.set(t.getId(), 1);
                b.set(t.getText(), "from java");
                return Unit.INSTANCE;
            });

            Query query = QueryKt.select(QuerySourceKt.from(db, Notes.INSTANCE), Notes.INSTANCE.getText());
            List<String> texts = QueryKt.map(query, row -> row.get(Notes.INSTANCE.getText()));
            assertEquals(List.of("from java"), texts);
        } finally {
            app.close();
        }
    }
}
