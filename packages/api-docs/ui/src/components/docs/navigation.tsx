"use client";
import { useEffect, useMemo, useState } from "react";
import { ArrowLeft, ArrowRight } from "lucide-react";
import { cn } from "@/lib/utils";
import { useDocs } from "./provider";
import { Link } from "./link";
import { hrefOf, type Route } from "@/lib/route";
import type { ApiSpec } from "@/lib/spec";

type Item = { route: Route; title: string };

/** Every page in reading order: the guides, then each tag's endpoints, in the order the sidebar lists them. */
export function readingOrder(spec: ApiSpec): Item[] {
  return [
    ...spec.pages.map((p, index): Item => ({ route: { kind: "guide", index }, title: p.title })),
    ...spec.tags.flatMap((t) => t.operations.map((op): Item => ({ route: { kind: "op", id: op.id }, title: op.summary || op.name }))),
  ];
}

/** Previous and next page at the foot of a guide or an endpoint, so a reader can go through the reference in order. */
export function Pager({ current }: { current: Route }) {
  const { spec } = useDocs();
  const items = useMemo(() => (spec ? readingOrder(spec) : []), [spec]);
  const here = hrefOf(current);
  const at = items.findIndex((i) => hrefOf(i.route) === here);
  if (at < 0) return null;
  return (
    <nav aria-label="Pagination" className="mt-16 grid gap-3 border-t pt-8 sm:grid-cols-2">
      <PagerCard item={items[at - 1]} direction="prev" />
      <PagerCard item={items[at + 1]} direction="next" />
    </nav>
  );
}

function PagerCard({ item, direction }: { item?: Item; direction: "prev" | "next" }) {
  if (!item) return <span className="hidden sm:block" aria-hidden />;
  const prev = direction === "prev";
  return (
    <Link
      to={item.route}
      className={cn(
        "group flex min-w-0 flex-col gap-1.5 rounded-xl border p-4 no-underline transition-colors hover:border-primary/40 hover:bg-muted/40",
        !prev && "sm:items-end sm:text-right",
      )}
    >
      <span className="flex items-center gap-1.5 text-xs font-medium text-muted-foreground">
        {prev && <ArrowLeft className="size-3.5" />}
        {prev ? "Previous" : "Next"}
        {!prev && <ArrowRight className="size-3.5" />}
      </span>
      <span className="w-full truncate text-sm font-semibold text-foreground group-hover:text-primary">{item.title}</span>
    </Link>
  );
}

export type Heading = { level: number; text: string; id: string };

/** The id of the heading being read: the last one whose top has reached the top of the window. */
function useActiveHeading(ids: string[]): string | undefined {
  const [active, setActive] = useState<string | undefined>(ids[0]);
  const key = ids.join("\n");
  useEffect(() => {
    let frame = 0;
    const update = () => {
      frame = 0;
      let current = ids[0];
      for (const id of ids) {
        const el = document.getElementById(id);
        if (el && el.getBoundingClientRect().top <= 120) current = id;
      }
      setActive(current);
    };
    const onScroll = () => {
      if (!frame) frame = requestAnimationFrame(update);
    };
    update();
    window.addEventListener("scroll", onScroll, { passive: true });
    return () => {
      window.removeEventListener("scroll", onScroll);
      if (frame) cancelAnimationFrame(frame);
    };
    // ids is derived from key; keying on the string avoids re-subscribing on every render.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key]);
  return active;
}

/** "On this page": the guide's headings, with the section being read marked as you scroll. */
export function Outline({ headings }: { headings: Heading[] }) {
  const active = useActiveHeading(headings.map((h) => h.id));
  return (
    <nav aria-label="On this page" className="text-sm">
      <div className="mb-3 text-[0.7rem] font-semibold tracking-wider text-muted-foreground uppercase">On this page</div>
      <ul className="space-y-0.5">
        {headings.map((h, i) => {
          const on = active === h.id;
          return (
            <li key={`${h.id}-${i}`}>
              <a
                href={`#${h.id}`}
                aria-current={on ? "location" : undefined}
                onClick={(e) => {
                  e.preventDefault();
                  document.getElementById(h.id)?.scrollIntoView({ behavior: "smooth", block: "start" });
                }}
                className={cn(
                  "-ml-px block truncate border-l py-1 leading-snug transition-colors",
                  h.level === 3 ? "pl-6" : "pl-3",
                  on ? "border-primary font-medium text-primary" : "border-transparent text-muted-foreground hover:border-border hover:text-foreground",
                )}
              >
                {h.text}
              </a>
            </li>
          );
        })}
      </ul>
    </nav>
  );
}
