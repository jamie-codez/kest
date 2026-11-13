"use client";
import { useState } from "react";

export type Sample = { id: string; label: string; html: string };

/** Language tabs over pre-highlighted code (highlighted on the server at build time, so no highlighter ships to the browser). */
export function CodeTabs({ samples }: { samples: Sample[] }) {
  const [active, setActive] = useState(samples[0].id);
  const current = samples.find((s) => s.id === active) ?? samples[0];
  return (
    <div className="mx-auto mt-14 max-w-2xl overflow-hidden rounded-xl border bg-card text-left shadow-sm">
      <div role="tablist" aria-label="Language" className="flex gap-1 overflow-x-auto border-b bg-muted/40 px-2 pt-2">
        {samples.map((s) => (
          <button
            key={s.id}
            role="tab"
            aria-selected={s.id === active}
            onClick={() => setActive(s.id)}
            className={`rounded-t-md px-3.5 py-1.5 font-mono text-xs transition ${s.id === active ? "border border-b-0 bg-card text-foreground" : "text-muted-foreground hover:text-foreground"}`}
          >
            {s.label}
          </button>
        ))}
      </div>
      <div className="hero-code overflow-x-auto p-5 text-[0.8rem] leading-relaxed" dangerouslySetInnerHTML={{ __html: current.html }} />
    </div>
  );
}
