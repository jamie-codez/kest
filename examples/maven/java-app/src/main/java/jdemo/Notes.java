package jdemo;

import io.kest.core.Injectable;

@Injectable
public class Notes {
    private final java.util.concurrent.CopyOnWriteArrayList<NewNote> all = new java.util.concurrent.CopyOnWriteArrayList<>();
    public int add(NewNote n) { all.add(n); return all.size(); }
    public int count() { return all.size(); }
}
