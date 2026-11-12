package jdemo;

import io.kest.orm.CrudRepository;
import io.kest.orm.NativeQuery;
import io.kest.orm.Repository;
import java.util.List;
import java.util.Optional;

public final class Repositories {
    private Repositories() { }

    @Repository("main")
    public interface BookRepository extends CrudRepository<Book, Long> {
        Optional<Book> findByIsbn(String isbn);
        List<Book> findByAuthorOrderByTitleAsc(String author);
        List<Book> findByPagesGreaterThan(int pages);
        long countByAuthor(String author);
        boolean existsByIsbn(String isbn);

        @NativeQuery("select * from books where title ilike :pattern order by id")
        List<Book> searchTitles(String pattern);
    }

    @Repository("main")
    public interface ReaderRepository extends CrudRepository<Reader, Long> {
        List<Reader> findByActiveTrue();
    }

    @Repository("main")
    public interface ClubRepository extends CrudRepository<Club, String> { }

    @Repository("main")
    public interface MemberRepository extends CrudRepository<Member, String> { }
}
