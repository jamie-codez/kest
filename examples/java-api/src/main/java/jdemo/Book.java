package jdemo;

import io.kest.orm.Column;
import io.kest.orm.Entity;
import io.kest.orm.Generated;
import io.kest.orm.Id;
import io.kest.orm.Unique;
import io.kest.orm.Version;

/** A Java record as an entity: immutable, no Kotlin anywhere. */
@Entity("books")
public record Book(
        @Id @Generated Long id,
        @Unique @Column(nullable = false) String isbn,
        @Column(nullable = false) String title,
        @Column(nullable = false) String author,
        int pages,
        @Version long version) {
}
