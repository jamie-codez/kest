import Link from "next/link";
import { Info, Lightbulb, TriangleAlert, OctagonAlert } from "lucide-react";
import { Mermaid } from "./mermaid";
import { Pre } from "./pre";
import { cn } from "@/lib/utils";

const KINDS = {
  note: { icon: Info, cls: "border-sky-500/30 bg-sky-500/5", ic: "text-sky-500", label: "Note" },
  tip: { icon: Lightbulb, cls: "border-emerald-500/30 bg-emerald-500/5", ic: "text-emerald-500", label: "Tip" },
  warning: { icon: TriangleAlert, cls: "border-amber-500/40 bg-amber-500/5", ic: "text-amber-500", label: "Heads up" },
  gap: { icon: OctagonAlert, cls: "border-rose-500/30 bg-rose-500/5", ic: "text-rose-500", label: "Not built yet" },
} as const;

export function Callout({ type = "note", title, children }: { type?: keyof typeof KINDS; title?: string; children: React.ReactNode }) {
  const k = KINDS[type];
  const Icon = k.icon;
  return (
    <div className={cn("my-5 flex gap-3 rounded-xl border p-4 text-[0.92rem] [&_p]:m-0", k.cls)}>
      <Icon className={cn("mt-0.5 size-5 shrink-0", k.ic)} />
      <div className="min-w-0 space-y-1.5">
        <p className="!m-0 font-semibold text-foreground">{title ?? k.label}</p>
        <div className="space-y-2">{children}</div>
      </div>
    </div>
  );
}

export function Cards({ children }: { children: React.ReactNode }) {
  return <div className="not-prose my-6 grid gap-3 sm:grid-cols-2">{children}</div>;
}

export function Card({ title, href, children }: { title: string; href: string; children?: React.ReactNode }) {
  return (
    <Link href={href} className="group rounded-xl border bg-card p-4 no-underline transition hover:border-primary/50 hover:shadow-sm">
      <p className="font-semibold text-foreground group-hover:text-primary">{title}</p>
      <p className="mt-1 text-sm text-muted-foreground">{children}</p>
    </Link>
  );
}

export const mdxComponents = {
  Callout, Cards, Card, Mermaid, pre: Pre,
  a: ({ href = "", ...p }: React.ComponentProps<"a">) =>
    href.startsWith("/") ? <Link href={href} {...p} /> : <a href={href} target={href.startsWith("#") ? undefined : "_blank"} rel="noreferrer" {...p} />,
};
