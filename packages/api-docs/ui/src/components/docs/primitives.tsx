"use client";
import { useState, type ReactNode } from "react";
import { Check, Copy, Lock } from "lucide-react";
import { cn } from "@/lib/utils";
import { Button } from "@/components/ui/button";
import { Json } from "@/lib/json";
import { refOf, typeLabel } from "@/lib/examples";
import type { ParamDoc, PropDoc, SchemaDoc, TypeRef } from "@/lib/spec";
import { useDocs } from "./provider";
import { Link } from "./link";

const METHOD_CLASS: Record<string, string> = {
  GET: "method-get",
  POST: "method-post",
  PUT: "method-put",
  PATCH: "method-patch",
  DELETE: "method-delete",
};

export function MethodBadge({ method, className }: { method: string; className?: string }) {
  return (
    <span
      className={cn(
        "inline-flex min-w-[3.25rem] items-center justify-center rounded-md px-1.5 py-0.5 font-mono text-[0.68rem] font-semibold tracking-wide uppercase",
        METHOD_CLASS[method] ?? "bg-muted text-muted-foreground",
        className,
      )}
    >
      {method}
    </span>
  );
}

export function copyText(text: string): Promise<void> {
  if (navigator.clipboard?.writeText) return navigator.clipboard.writeText(text).catch(() => fallbackCopy(text));
  fallbackCopy(text);
  return Promise.resolve();
}

function fallbackCopy(text: string) {
  const ta = document.createElement("textarea");
  ta.value = text;
  ta.style.position = "fixed";
  ta.style.opacity = "0";
  document.body.appendChild(ta);
  ta.select();
  try {
    document.execCommand("copy");
  } catch {
    /* no clipboard: nothing else to do */
  }
  ta.remove();
}

export function CopyButton({ text, label = "Copy" }: { text: string; label?: string }) {
  const [done, setDone] = useState(false);
  return (
    <Button
      type="button"
      variant="ghost"
      size="sm"
      className="h-7 gap-1.5 px-2 text-xs text-muted-foreground"
      onClick={() => {
        void copyText(text).then(() => {
          setDone(true);
          window.setTimeout(() => setDone(false), 1400);
        });
      }}
      aria-label={done ? "Copied" : label}
    >
      {done ? <Check className="size-3.5" /> : <Copy className="size-3.5" />}
      {done ? "Copied" : label}
    </Button>
  );
}

/** A code block with a copy button. JSON is coloured; other text is shown as it is. */
export function CodeBlock({ code, lang, title, actions }: { code: string; lang?: string; title?: string; actions?: ReactNode }) {
  return (
    <div className="code-block group/code relative overflow-hidden rounded-xl border bg-code">
      {(title || actions) && (
        <div className="flex items-center justify-between gap-2 border-b px-3 py-1.5">
          <span className="font-mono text-xs text-muted-foreground">{title ?? lang ?? ""}</span>
          <div className="flex items-center gap-1">
            {actions}
            <CopyButton text={code} />
          </div>
        </div>
      )}
      {!(title || actions) && (
        <div className="absolute top-2 right-2 z-10 opacity-0 transition-opacity group-hover/code:opacity-100">
          <CopyButton text={code} />
        </div>
      )}
      <pre>
        <code>{lang === "json" ? <Json text={code} /> : code}</code>
      </pre>
    </div>
  );
}

/** Renders a path with its {parameters} picked out. */
export function PathText({ path, className }: { path: string; className?: string }) {
  const parts = path.split(/(\{[^}]+\})/g);
  return (
    <span className={cn("font-mono", className)}>
      {parts.map((p, i) =>
        /^\{/.test(p) ? (
          <span key={i} className="rounded bg-primary/10 px-0.5 text-primary">
            {p}
          </span>
        ) : (
          <span key={i}>{p}</span>
        ),
      )}
    </span>
  );
}

export function Section({ id, title, children, aside }: { id?: string; title: string; children: ReactNode; aside?: ReactNode }) {
  return (
    <section id={id} className="scroll-mt-20">
      <div className="mb-3 flex items-center justify-between gap-3 border-b pb-2">
        <h2 className="text-[0.95rem] font-semibold tracking-tight">{title}</h2>
        {aside}
      </div>
      {children}
    </section>
  );
}

export function Chip({ children, tone = "neutral", className }: { children: ReactNode; tone?: "neutral" | "primary" | "warn" | "danger" | "ok"; className?: string }) {
  const tones: Record<string, string> = {
    neutral: "bg-muted text-muted-foreground",
    primary: "bg-accent text-accent-foreground",
    warn: "bg-[color-mix(in_oklch,var(--put)_16%,transparent)] text-[var(--put)]",
    danger: "bg-[color-mix(in_oklch,var(--delete)_14%,transparent)] text-[var(--delete)]",
    ok: "bg-[color-mix(in_oklch,var(--get)_14%,transparent)] text-[var(--get)]",
  };
  return (
    <span className={cn("inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[0.72rem] font-medium whitespace-nowrap", tones[tone], className)}>
      {children}
    </span>
  );
}

export function StatusChip({ status, text }: { status: number; text?: string }) {
  const tone = status >= 500 ? "danger" : status >= 400 ? "warn" : status >= 300 ? "primary" : "ok";
  return (
    <span className="inline-flex items-center gap-2">
      <Chip tone={tone} className="font-mono text-[0.8rem]">
        {status}
      </Chip>
      {text && <span className="text-sm text-muted-foreground">{text}</span>}
    </span>
  );
}

/** A field, parameter or property: name, type, whether it is required, what it means and its rules. */
export function FieldRow({ item, seen }: { item: Pick<PropDoc, "name" | "type" | "required" | "description" | "example"> & { constraints?: string[]; in?: string }; seen: string[] }) {
  const { schemas } = useDocs();
  const ref = refOf(item.type, schemas);
  const values = item.type.kind === "enum" ? item.type.values ?? [] : [];
  const rules = item.constraints ?? [];
  return (
    <div className="grid gap-1.5 py-4 first:pt-1 last:pb-0">
      <div className="flex flex-wrap items-center gap-x-2 gap-y-1">
        <code className="font-mono text-[0.86rem] font-semibold text-foreground">{item.name}</code>
        <span className="font-mono text-[0.74rem] text-muted-foreground">{typeLabel(item.type)}</span>
        {item.in && <Chip>{item.in}</Chip>}
        {item.required ? <Chip tone="primary">required</Chip> : <span className="text-[0.72rem] text-muted-foreground">optional</span>}
      </div>
      {item.description && <p className="text-sm leading-relaxed text-muted-foreground">{item.description}</p>}
      {values.length > 0 && (
        <div className="flex flex-wrap gap-1.5">
          {values.map((v) => (
            <Chip key={v} className="font-mono">
              {v}
            </Chip>
          ))}
        </div>
      )}
      {rules.length > 0 && (
        <div className="flex flex-wrap gap-1.5">
          {rules.map((r) => (
            <Chip key={r} tone="neutral" className="font-mono" >
              {r}
            </Chip>
          ))}
        </div>
      )}
      {item.example && (
        <p className="text-xs text-muted-foreground">
          e.g. <code className="font-mono text-foreground/80">{item.example}</code>
        </p>
      )}
      {ref && !seen.includes(ref) && <NestedModel name={ref} seen={seen} />}
    </div>
  );
}

function NestedModel({ name, seen }: { name: string; seen: string[] }) {
  const { schemas } = useDocs();
  const schema: SchemaDoc | undefined = schemas[name];
  if (!schema) return null;
  return (
    <details className="group/nested mt-1 rounded-lg border bg-card/60">
      <summary className="flex cursor-pointer list-none items-center gap-2 px-3 py-2 text-xs font-medium text-muted-foreground hover:text-foreground">
        <span className="transition-transform group-open/nested:rotate-90">›</span>
        Properties of <span className="font-mono text-foreground">{name}</span>
      </summary>
      <div className="border-t px-3 divide-y">
        {schema.properties.length === 0 && <p className="py-3 text-xs text-muted-foreground">No properties.</p>}
        {schema.properties.map((p) => (
          <FieldRow key={p.name} item={p} seen={[...seen, name]} />
        ))}
      </div>
    </details>
  );
}

export function FieldList({ items, seen = [] }: { items: Array<ParamDoc | PropDoc>; seen?: string[] }) {
  if (!items.length) return <p className="py-3 text-sm text-muted-foreground">None.</p>;
  return (
    <div className="divide-y">
      {items.map((p, i) => (
        <FieldRow key={`${p.name}-${i}`} item={p} seen={seen} />
      ))}
    </div>
  );
}

export function TypePill({ type }: { type: TypeRef | null }) {
  const { schemas } = useDocs();
  const ref = refOf(type, schemas);
  if (ref) return <Link to={{ kind: "model", name: ref }} className="font-mono text-sm text-primary hover:underline">{typeLabel(type)}</Link>;
  return <span className="font-mono text-sm text-muted-foreground">{typeLabel(type)}</span>;
}

export function AuthBadge({ roles, secured }: { roles: string[]; secured: boolean }) {
  if (!secured) return null;
  return (
    <Chip tone="primary">
      <Lock className="size-3" />
      {roles.length ? `Requires ${roles.join(" or ")}` : "Requires a token"}
    </Chip>
  );
}
