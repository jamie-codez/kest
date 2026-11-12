package jdemo;

import io.kest.orm.Cascade;
import io.kest.orm.Entity;
import io.kest.orm.Generated;
import io.kest.orm.Id;
import io.kest.orm.OneToMany;
import java.util.List;

/** A Java class with relations: members are saved and removed with the club, orphans are deleted, and a second view of the same rows loads on first access. */
@Entity("java_clubs")
public class Club {
    @Id @Generated private String id;
    private String name;
    /** null means "not loaded", which is what lets saving the club leave the members alone. */
    @OneToMany(target = Member.class, mappedBy = "clubId", cascade = {Cascade.PERSIST, Cascade.REMOVE}, orphanRemoval = true)
    private List<Member> members;
    @OneToMany(target = Member.class, mappedBy = "clubId")
    private kotlin.Lazy<List<Member>> roster;

    public Club() { }
    public Club(String name) { this.name = name; }
    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public List<Member> getMembers() { return members; }
    public void setMembers(List<Member> members) { this.members = members; }
    public kotlin.Lazy<List<Member>> getRoster() { return roster; }
    public void setRoster(kotlin.Lazy<List<Member>> roster) { this.roster = roster; }
}
