package jdemo;

import io.kest.orm.Column;
import io.kest.orm.Entity;
import io.kest.orm.Generated;
import io.kest.orm.Id;

/** A plain mutable Java class as an entity: no-arg constructor plus getters and setters. */
@Entity("readers")
public class Reader {
    @Id @Generated private Long id;
    @Column(nullable = false) private String name;
    private boolean active = true;

    public Reader() { }
    public Reader(String name) { this.name = name; }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
}
