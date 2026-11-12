package jdemo;

import io.kest.orm.Entity;
import io.kest.orm.Generated;
import io.kest.orm.Id;

@Entity("java_members")
public class Member {
    @Id @Generated private String id;
    private String clubId = "";
    private String name;

    public Member() { }
    public Member(String name) { this.name = name; }
    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getClubId() { return clubId; }
    public void setClubId(String clubId) { this.clubId = clubId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
}
