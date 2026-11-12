"use client";
import { useEffect, useMemo, useState } from "react";
import { useRouter } from "next/navigation";
import { FileText, Search } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Command, CommandDialog, CommandEmpty, CommandGroup, CommandInput, CommandItem, CommandList } from "@/components/ui/command";

type Entry = { slug: string; title: string; description: string; section: string; headings: string[]; text: string };

function score(e: Entry, q: string) {
  const t = e.title.toLowerCase(), h = e.headings.join(" ").toLowerCase(), d = e.description.toLowerCase(), x = e.text.toLowerCase();
  let s = 0;
  for (const w of q.toLowerCase().split(/\s+/).filter(Boolean)) {
    let ws = 0;
    if (t.includes(w)) ws += 10;
    if (h.includes(w)) ws += 5;
    if (d.includes(w)) ws += 3;
    if (x.includes(w)) ws += 1;
    if (ws === 0) return 0;
    s += ws;
  }
  return s;
}

export function SearchDialog() {
  const [open, setOpen] = useState(false);
  const [q, setQ] = useState("");
  const [entries, setEntries] = useState<Entry[]>([]);
  const router = useRouter();

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "k") { e.preventDefault(); setOpen((o) => !o); }
    };
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
  }, []);
  useEffect(() => {
    if (open && entries.length === 0) fetch("/search-index.json").then((r) => r.json()).then(setEntries).catch(() => {});
  }, [open, entries.length]);

  const results = useMemo(() => {
    if (!q.trim()) return entries.slice(0, 8);
    return entries.map((e) => ({ e, s: score(e, q) })).filter((x) => x.s > 0).sort((a, b) => b.s - a.s).slice(0, 10).map((x) => x.e);
  }, [entries, q]);

  return (
    <>
      <Button variant="outline" className="h-9 w-9 justify-center gap-2 px-0 text-muted-foreground sm:w-64 sm:justify-start sm:px-3 font-normal" onClick={() => setOpen(true)} aria-label="Search">
        <Search className="size-4" />
        <span className="hidden sm:inline">Search docs…</span>
        <kbd className="ml-auto hidden rounded border bg-muted px-1.5 font-mono text-[0.65rem] sm:inline">⌘K</kbd>
      </Button>
      <CommandDialog open={open} onOpenChange={setOpen} title="Search" description="Search the documentation">
        <Command shouldFilter={false}>
        <CommandInput placeholder="Search the documentation…" value={q} onValueChange={setQ} />
        <CommandList>
          <CommandEmpty>No results for “{q}”.</CommandEmpty>
          <CommandGroup heading={q ? "Results" : "Pages"}>
            {results.map((e) => (
              <CommandItem key={e.slug} value={`${e.slug} ${e.title}`} onSelect={() => { setOpen(false); setQ(""); router.push(`/docs/${e.slug}`); }}>
                <FileText className="size-4 text-muted-foreground" />
                <div className="flex min-w-0 flex-col">
                  <span>{e.title}</span>
                  <span className="truncate text-xs text-muted-foreground">{e.section}{e.description ? ` · ${e.description}` : ""}</span>
                </div>
              </CommandItem>
            ))}
          </CommandGroup>
        </CommandList>
        </Command>
      </CommandDialog>
    </>
  );
}
