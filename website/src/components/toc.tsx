"use client";
import { useEffect, useState } from "react";
import type { Heading } from "@/lib/docs";
import { cn } from "@/lib/utils";

export function Toc({ headings }: { headings: Heading[] }) {
  const [active, setActive] = useState<string>("");
  useEffect(() => {
    const els = headings.map((h) => document.getElementById(h.id)).filter(Boolean) as HTMLElement[];
    const obs = new IntersectionObserver(
      (entries) => {
        const visible = entries.filter((e) => e.isIntersecting).sort((a, b) => a.boundingClientRect.top - b.boundingClientRect.top);
        if (visible[0]) setActive(visible[0].target.id);
      },
      { rootMargin: "-80px 0px -70% 0px" },
    );
    els.forEach((el) => obs.observe(el));
    return () => obs.disconnect();
  }, [headings]);
  if (headings.length === 0) return null;
  return (
    <div className="text-sm">
      <p className="mb-3 text-[0.7rem] font-semibold uppercase tracking-wider text-muted-foreground">On this page</p>
      <ul className="space-y-1.5 border-l border-border">
        {headings.map((h) => (
          <li key={h.id}>
            <a
              href={`#${h.id}`}
              className={cn(
                "-ml-px block border-l py-0.5 transition-colors",
                h.depth === 3 ? "pl-7" : "pl-4",
                active === h.id ? "border-primary font-medium text-primary" : "border-transparent text-muted-foreground hover:text-foreground",
              )}
            >
              {h.text}
            </a>
          </li>
        ))}
      </ul>
    </div>
  );
}
