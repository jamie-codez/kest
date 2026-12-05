package jdemo;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.kest.core.Container;
import io.kest.core.Kest;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Cascade, orphan removal and lazy relations on plain Java classes. Needs PostgreSQL (tools/test-infra.sh up db); skipped only when it is unreachable. */
class JavaRelationsTest {
    private Container start() {
        assumeTrue(TestDatabase.reachable(), "database not reachable: start tools/test-infra.sh up db");
        return Kest.create(AppModule.class, o -> o.importModules(Application.orm()));
    }

    @Test
    void cascadeOrphanRemovalAndLazyWorkOnJavaClasses() {
        Container app = start();
        try {
            Repositories.ClubRepository clubs = app.get(Repositories.ClubRepository.class);
            Repositories.MemberRepository members = app.get(Repositories.MemberRepository.class);
            members.deleteAll(); clubs.deleteAll();

            Club c = new Club("Chess");
            c.setMembers(List.of(new Member("ann"), new Member("bob"), new Member("cy")));
            Club saved = clubs.save(c);
            assertNotNull(saved.getMembers().get(0).getId(), "cascade PERSIST saved the members");
            assertEquals(saved.getId(), saved.getMembers().get(0).getClubId(), "and set their foreign key");
            assertEquals(3, members.count());

            // lazy: the query runs on first access
            Club read = clubs.findById(saved.getId());
            assertFalse(read.getRoster().isInitialized());
            assertEquals(3, read.getRoster().getValue().size());
            assertNull(read.getMembers(), "an unloaded relation stays null");

            // null means not loaded: saving the club leaves its members alone
            read.setName("Chess club"); clubs.save(read);
            assertEquals(3, members.count());

            // orphan removal: a shorter list deletes the members that are gone
            Club loaded = clubs.findWith(saved.getId(), "members");
            loaded.setMembers(loaded.getMembers().stream().filter(m -> !m.getName().equals("bob")).toList());
            clubs.save(loaded);
            assertEquals(2, members.count());

            // cascade REMOVE
            assertTrue(clubs.deleteById(saved.getId()));
            assertEquals(0, members.count());
        } finally { app.close(); }
    }
}
