"use client";
import { useEffect, useState } from "react";
import Link from "next/link";
import { usePathname } from "next/navigation";
import { ChevronRight } from "lucide-react";
import { NAV } from "@/lib/nav";
import { cn } from "@/lib/utils";

const STORE = "kest-docs-nav-open";

/** The docs sidebar. Sections start folded; the one holding the current page is open, and what you open stays open next time. */
export function SidebarNav({ onNavigate }: { onNavigate?: () => void }) {
  const path = usePathname();
  const here = NAV.find((s) => s.items.some((i) => path === `/docs/${i.slug}`))?.title;
  // folded by default; the section of the current page is open from the first paint
  const [opened, setOpened] = useState<Set<string>>(new Set());

  useEffect(() => {
    try { setOpened(new Set(JSON.parse(localStorage.getItem(STORE) ?? "[]"))); } catch { /* storage unavailable */ }
  }, []);

  const toggle = (title: string) =>
    setOpened((c) => {
      const n = new Set(c);
      // a section that is open only because it holds the current page is closed by adding nothing and hiding it explicitly
      if (n.has(title) || (title === here && !c.has("~" + title))) { n.delete(title); n.add("~" + title); } else { n.add(title); n.delete("~" + title); }
      try { localStorage.setItem(STORE, JSON.stringify([...n])); } catch { /* ignore */ }
      return n;
    });

  return (
    <nav className="space-y-1 text-sm">
      {NAV.map((section) => {
        // a section holding the current page is highlighted like its active item, so the open page is visible when the section is folded
        const holdsPage = section.title === here;
        const open = opened.has(section.title) || (holdsPage && !opened.has("~" + section.title));
        return (
          <div key={section.title}>
            <button
              type="button"
              onClick={() => toggle(section.title)}
              aria-expanded={open}
              className={cn(
                "group flex w-full items-center justify-between rounded-lg px-3 py-1.5 text-left text-[0.84rem] font-bold uppercase tracking-wider transition-colors",
                holdsPage ? "bg-accent text-accent-foreground" : "text-muted-foreground hover:bg-muted hover:text-foreground",
              )}
            >
              <span>{section.title}</span>
              <ChevronRight className={cn("size-3.5 transition-transform", open && "rotate-90")} />
            </button>
            <div className={cn("grid transition-[grid-template-rows] duration-200", open ? "grid-rows-[1fr]" : "grid-rows-[0fr]")}>
              <ul className="ml-4 min-h-0 space-y-0.5 overflow-hidden border-l pl-2 pb-2 pt-0.5">
                {section.items.map((item) => {
                  const href = `/docs/${item.slug}`;
                  const active = path === href;
                  return (
                    <li key={item.slug}>
                      <Link
                        href={href}
                        aria-current={active ? "page" : undefined}
                        onClick={onNavigate}
                        tabIndex={open ? 0 : -1}
                        className={cn(
                          "block rounded-lg px-3 py-1.5 transition-colors",
                          active ? "bg-accent font-medium text-accent-foreground" : "text-muted-foreground hover:bg-muted hover:text-foreground",
                        )}
                      >
                        {item.title}
                        {item.status === "todo" && <span className="ml-2 rounded bg-muted px-1.5 py-0.5 align-middle text-[0.6rem] font-semibold uppercase tracking-wide text-muted-foreground">soon</span>}
                      </Link>
                    </li>
                  );
                })}
              </ul>
            </div>
          </div>
        );
      })}
    </nav>
  );
}
