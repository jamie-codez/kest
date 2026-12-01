"use client";
import { useMemo, useState, type ReactNode } from "react";
import { ArrowRight, Lock, Send, Loader2 } from "lucide-react";
import { cn } from "@/lib/utils";
import { useDocs } from "./provider";
import { Link } from "./link";
import { Prose, slugify } from "./markdown";
import { AuthBadge, Chip, CodeBlock, FieldList, MethodBadge, PathText, Section, StatusChip, TypePill, CopyButton } from "./primitives";
import { Button } from "@/components/ui/button";
import { exampleOf, refOf, typeLabel } from "@/lib/examples";
import { buildRequest, send, snippet, type Form, type Lang, type SendResult } from "@/lib/request";
import type { Operation, SchemaDoc, Tag } from "@/lib/spec";
import { Textarea } from "@/components/ui/textarea";
import { Skeleton } from "./skeleton";
import { describeScheme } from "@/lib/security";
import { Outline, Pager, type Heading } from "./navigation";
import { operationMarkdown } from "@/lib/export";

/** A page frame: the readable column, with an optional sticky side panel on wide screens. */
/** The footer (Previous and Next) comes after both columns, so on a phone the side panel is read before it. */
function Frame({ children, side, footer }: { children: ReactNode; side?: ReactNode; footer?: ReactNode }) {
  if (!side) {
    return (
      <div className="mx-auto w-full max-w-[52rem] px-5 py-10 sm:px-8 lg:px-12">
        {children}
        {footer}
      </div>
    );
  }
  return (
    <>
      <div className="grid w-full grid-cols-[minmax(0,1fr)] gap-10 px-5 pt-10 sm:px-8 xl:grid-cols-[minmax(0,1fr)_minmax(22rem,30rem)] xl:gap-12 xl:px-12">
        <div className="min-w-0 max-w-[48rem]">{children}</div>
        <div className="min-w-0 xl:sticky xl:top-20 xl:max-h-[calc(100vh-6rem)] xl:self-start xl:overflow-y-auto xl:pb-6">{side}</div>
      </div>
      {footer && <div className="w-full px-5 pb-10 sm:px-8 xl:px-12"><div className="max-w-[48rem]">{footer}</div></div>}
    </>
  );
}

export function LoadingPage() {
  return (
    <div className="mx-auto w-full max-w-[52rem] space-y-4 px-5 py-12 sm:px-8 lg:px-12">
      <Skeleton className="h-9 w-64" />
      <Skeleton className="h-4 w-full max-w-xl" />
      <Skeleton className="h-4 w-full max-w-lg" />
      <Skeleton className="mt-8 h-32 w-full" />
    </div>
  );
}

export function ErrorPage({ error, base }: { error: string; base: string }) {
  return (
    <div className="mx-auto w-full max-w-[52rem] px-5 py-12 sm:px-8 lg:px-12">
      <h1 className="text-2xl font-semibold tracking-tight">The reference did not load</h1>
      <p className="mt-3 text-muted-foreground">
        The page could not read <code className="font-mono text-foreground">{base}/spec.json</code> ({error}). Check that the server is running and that the docs are enabled.
      </p>
    </div>
  );
}

export function MissingPage() {
  return (
    <Frame>
      <h1 className="text-2xl font-semibold tracking-tight">Nothing here</h1>
      <p className="mt-3 text-muted-foreground">That page does not exist in this reference.</p>
      <Link to={{ kind: "home" }} className="mt-6 inline-flex items-center gap-1.5 text-sm font-medium text-primary hover:underline">
        Back to the overview <ArrowRight className="size-3.5" />
      </Link>
    </Frame>
  );
}

function TagCard({ tag }: { tag: Tag }) {
  const methods = [...new Set(tag.operations.map((o) => o.method))];
  return (
    <Link
      to={{ kind: "tag", name: tag.name }}
      className="group flex flex-col gap-3 rounded-xl border bg-card/70 p-5 no-underline transition-all hover:-translate-y-px hover:border-primary/40 hover:shadow-sm"
    >
      <div className="flex items-start justify-between gap-3">
        <h3 className="text-[0.98rem] font-semibold tracking-tight text-foreground">{tag.name}</h3>
        <ArrowRight className="mt-1 size-4 text-muted-foreground transition-transform group-hover:translate-x-0.5 group-hover:text-primary" />
      </div>
      {tag.description && <p className="line-clamp-2 text-sm leading-relaxed text-muted-foreground">{tag.description}</p>}
      <div className="mt-auto flex flex-wrap items-center gap-1.5 pt-1">
        {methods.map((m) => (
          <MethodBadge key={m} method={m} className="min-w-0 px-1.5 text-[0.62rem]" />
        ))}
        <span className="ml-auto text-xs text-muted-foreground">
          {tag.operations.length} endpoint{tag.operations.length === 1 ? "" : "s"}
        </span>
      </div>
    </Link>
  );
}

export function Overview() {
  const { spec, config, tags, server, schemas, load } = useDocs();
  const description = spec?.description ?? "";
  const schemes = Object.values(spec?.securitySchemes ?? {}).map(describeScheme);
  const count = tags.reduce((n, t) => n + t.operations.length, 0);
  return (
    <Frame>
      <div className="mb-10">
        <p className="mb-3 text-xs font-semibold tracking-[0.18em] text-primary uppercase">API reference</p>
        <h1 className="text-[2.4rem] leading-[1.1] font-semibold tracking-[-0.02em] text-foreground">{spec?.title ?? config.title}</h1>
        {description && <p className="mt-4 max-w-2xl text-[1.05rem] leading-relaxed text-muted-foreground">{description}</p>}
      </div>

      <div className="grid gap-3 sm:grid-cols-3">
        <Fact label="Base URL" value={server.replace(/\/+$/, "")} mono />
        <Fact label="Endpoints" value={String(count)} />
        <Fact label="Authentication" value={schemes.length ? schemes.join(", ") : "Bearer token"} />
      </div>

      {load.status === "ready" && spec && spec.pages.length > 0 && (
        <div className="mt-12">
          <h2 className="mb-4 text-lg font-semibold tracking-tight">Guides</h2>
          <div className="grid gap-3 sm:grid-cols-2">
            {spec.pages.map((p, i) => (
              <Link
                key={i}
                to={{ kind: "guide", index: i }}
                className="flex items-center justify-between gap-3 rounded-xl border bg-card/70 px-5 py-4 text-sm font-medium no-underline transition-colors hover:border-primary/40"
              >
                {p.title}
                <ArrowRight className="size-4 text-muted-foreground" />
              </Link>
            ))}
          </div>
        </div>
      )}

      <div className="mt-12">
        <h2 className="mb-4 text-lg font-semibold tracking-tight">Endpoints</h2>
        <div className="grid gap-3 sm:grid-cols-2">
          {tags.map((t) => (
            <TagCard key={t.name} tag={t} />
          ))}
        </div>
        {tags.length === 0 && <p className="text-sm text-muted-foreground">No endpoints are documented yet.</p>}
      </div>

      {Object.keys(schemas).length > 0 && (
        <p className="mt-12 text-sm text-muted-foreground">
          {Object.keys(schemas).length} models are listed in the sidebar. Press <kbd className="rounded border px-1 font-mono text-xs">/</kbd> to search.
        </p>
      )}
    </Frame>
  );
}

function Fact({ label, value, mono }: { label: string; value: string; mono?: boolean }) {
  return (
    <div className="rounded-xl border bg-card/70 px-4 py-3.5">
      <div className="text-[0.7rem] font-semibold tracking-wider text-muted-foreground uppercase">{label}</div>
      <div className={cn("mt-1 truncate text-sm font-medium", mono && "font-mono")} title={value}>
        {value}
      </div>
    </div>
  );
}

export function TagPage({ name }: { name: string }) {
  const { tags } = useDocs();
  const tag = tags.find((t) => t.name === name);
  if (!tag) return <MissingPage />;
  return (
    <Frame>
      <p className="mb-2 text-xs font-semibold tracking-[0.18em] text-muted-foreground uppercase">Endpoints</p>
      <h1 className="text-[2rem] font-semibold tracking-[-0.02em]">{tag.name}</h1>
      {tag.description && <p className="mt-3 text-[1.02rem] leading-relaxed text-muted-foreground">{tag.description}</p>}
      <div className="mt-8 divide-y overflow-hidden rounded-xl border bg-card/60">
        {tag.operations.map((op) => (
          <Link key={op.id} to={{ kind: "op", id: op.id }} className="flex items-center gap-3 px-4 py-3.5 no-underline transition-colors hover:bg-muted/60">
            <MethodBadge method={op.method} />
            <PathText path={op.path} className="min-w-0 flex-1 truncate text-sm" />
            <span className={cn("hidden text-sm text-muted-foreground sm:inline", op.deprecated && "line-through")}>{op.summary}</span>
            {op.secured && <Lock className="size-3.5 shrink-0 text-muted-foreground" />}
          </Link>
        ))}
      </div>
    </Frame>
  );
}

export function GuidePage({ index }: { index: number }) {
  const { spec } = useDocs();
  const page = spec?.pages[index];
  if (!page) return <MissingPage />;
  const headings: Heading[] = page.markdown
    .split("\n")
    .map((l) => /^(##|###)\s+(.*)$/.exec(l))
    .filter((m): m is RegExpExecArray => m !== null)
    .map((m) => ({ level: m[1].length, text: m[2].trim(), id: slugify(m[2]) }));
  return (
    // The outline is a side column on wide screens only; on narrower ones the headings are the page.
    <Frame
      side={headings.length > 1 ? <div className="hidden xl:block"><Outline headings={headings} /></div> : undefined}
      footer={<Pager current={{ kind: "guide", index }} />}
    >
      <div className="mb-4 flex justify-end">
        <CopyButton text={page.markdown} label="Copy as Markdown" />
      </div>
      <Prose source={page.markdown} />
    </Frame>
  );
}

/** The body the request sends: a parsed schema's fields when it names one, otherwise the example. */
function BodySection({ op }: { op: Operation }) {
  const { schemas } = useDocs();
  if (!op.body) return null;
  const ref = refOf(op.body.type, schemas);
  const schema: SchemaDoc | undefined = ref ? schemas[ref] : undefined;
  return (
    <Section id="request-body" title="Request body">
      <div className="mb-3 flex flex-wrap items-center gap-2 text-sm">
        <span className="text-muted-foreground">Content type</span>
        <Chip className="font-mono">application/json</Chip>
        <span className="text-muted-foreground">·</span>
        <TypePill type={op.body.type} />
        {op.body.type.nullable && <Chip>nullable</Chip>}
      </div>
      {op.body.description && <p className="mb-3 text-sm leading-relaxed text-muted-foreground">{op.body.description}</p>}
      {schema ? <FieldList items={schema.properties} seen={[ref ?? ""]} /> : <p className="text-sm text-muted-foreground">Any JSON value of type <span className="font-mono">{typeLabel(op.body.type)}</span>.</p>}
    </Section>
  );
}

function ResponseCard({ r }: { r: Operation["responses"][number] }) {
  const { schemas } = useDocs();
  const ref = refOf(r.type, schemas);
  const schema = ref ? schemas[ref] : undefined;
  const example = r.type ? JSON.stringify(exampleOf(r.type, schemas), null, 2) : null;
  return (
    <div className="rounded-xl border bg-card/60 p-4">
      <div className="flex flex-wrap items-center gap-3">
        <StatusChip status={r.status} />
        <span className="text-sm text-foreground">{r.description}</span>
        {r.type && (
          <span className="ml-auto text-sm">
            <TypePill type={r.type} />
          </span>
        )}
      </div>
      {example && r.status < 300 && !(schema && schema.properties.length === 0) && (
        <details className="group mt-3">
          <summary className="cursor-pointer list-none text-xs font-medium text-muted-foreground hover:text-foreground">
            <span className="transition-transform inline-block group-open:rotate-90">›</span> Example response
          </summary>
          <div className="mt-2">
            <CodeBlock code={example} lang="json" />
          </div>
        </details>
      )}
    </div>
  );
}

export function OperationPage({ id }: { id: string }) {
  const { opById, tags, schemas, server } = useDocs();
  const op = opById[id];
  if (!op) return <MissingPage />;
  const tag = tags.find((t) => t.operations.some((o) => o.id === id));
  const groups = {
    path: op.params.filter((p) => p.in === "path"),
    query: op.params.filter((p) => p.in === "query"),
    header: op.params.filter((p) => p.in === "header"),
  };
  const roles = op.roles ?? [];
  const decorators = op.decorators.filter((d) => d !== "Public");
  return (
    <Frame
      side={
        <div className="space-y-5">
          <TryIt op={op} />
        </div>
      }
      footer={<Pager current={{ kind: "op", id }} />}
    >
      <nav className="mb-4 flex items-center gap-1.5 text-sm text-muted-foreground" aria-label="Breadcrumb">
        {tag && (
          <>
            <Link to={{ kind: "tag", name: tag.name }} className="hover:text-foreground">
              {tag.name}
            </Link>
            <span>/</span>
          </>
        )}
        <span className="truncate text-foreground">{op.summary || op.name}</span>
      </nav>

      <div className="flex flex-wrap items-center gap-3">
        <MethodBadge method={op.method} className="min-w-[4rem] py-1 text-xs" />
        <PathText path={op.path} className="min-w-0 text-[0.95rem] break-all text-foreground" />
        <CopyButton text={`${op.method} ${op.path}`} label="Copy" />
        <div className="ml-auto">
          <CopyButton text={operationMarkdown(op, schemas, server)} label="Copy as Markdown" />
        </div>
      </div>

      <h1 className={cn("mt-5 text-[2rem] leading-[1.15] font-semibold tracking-[-0.02em]", op.deprecated && "line-through decoration-2 opacity-70")}>
        {op.summary || op.name}
      </h1>
      <div className="mt-3 flex flex-wrap items-center gap-2">
        {op.deprecated && <Chip tone="warn">Deprecated</Chip>}
        <AuthBadge roles={roles} secured={op.secured} />
        {decorators.map((d) => (
          <Chip key={d} className="font-mono">
            @{d}
          </Chip>
        ))}
      </div>
      {op.description && (
        <div className="mt-5">
          <Prose source={op.description} />
        </div>
      )}

      <div className="mt-10 space-y-10">
        {groups.path.length > 0 && (
          <Section title="Path parameters">
            <FieldList items={groups.path} />
          </Section>
        )}
        {groups.query.length > 0 && (
          <Section title="Query parameters">
            <FieldList items={groups.query} />
          </Section>
        )}
        {groups.header.length > 0 && (
          <Section title="Headers">
            <FieldList items={groups.header} />
          </Section>
        )}
        <BodySection op={op} />
        {op.responses.length > 0 && (
          <Section title="Responses">
            <div className="space-y-3">
              {op.responses.map((r, i) => (
                <ResponseCard key={`${r.status}-${i}`} r={r} />
              ))}
            </div>
          </Section>
        )}
        {op.secured && roles.length === 0 && (
          <p className="text-sm text-muted-foreground">
            This endpoint needs a bearer token. Press <span className="font-medium text-foreground">Authorize</span> to set one.
          </p>
        )}
      </div>
    </Frame>
  );
}

const LANGS: Array<[Lang, string]> = [
  ["curl", "cURL"],
  ["js", "JavaScript"],
  ["py", "Python"],
];

/** The sandbox: edit the inputs, see the request as code, send it, read the response. */
export function TryIt({ op }: { op: Operation }) {
  const { form, setForm, result, setResult, token, server, setAuthOpen, setLang } = useDocs();
  const f = form(op);
  const r = buildRequest(op, f, server, token);
  const [sending, setSending] = useState(false);
  const [showHeaders, setShowHeaders] = useState(false);
  const res: SendResult | undefined = result(op.id);
  const update = (patch: Partial<Form>) => setForm(op.id, { ...f, ...patch });
  const bodyInvalid = (() => {
    if (!op.body) return false;
    try {
      JSON.parse(f.body);
      return false;
    } catch {
      return true;
    }
  })();

  const run = async () => {
    setSending(true);
    setResult(op.id, await send(r));
    setSending(false);
  };

  return (
    <div className="overflow-hidden rounded-2xl border bg-card shadow-sm">
      <div className="flex items-center justify-between gap-2 border-b px-4 py-3">
        <div className="text-sm font-semibold">Try it</div>
        <Button size="sm" onClick={run} disabled={sending || bodyInvalid} className="h-8 gap-1.5">
          {sending ? <Loader2 className="size-3.5 animate-spin" /> : <Send className="size-3.5" />}
          {sending ? "Sending" : "Send"}
        </Button>
      </div>

      <div className="max-h-[38vh] space-y-3 overflow-y-auto border-b px-4 py-4 xl:max-h-none">
        {op.params.length === 0 && !op.body && <p className="text-sm text-muted-foreground">No inputs.</p>}
        {op.params.map((p) => (
          <label key={`${p.in}-${p.name}`} className="grid gap-1 text-xs">
            <span className="flex items-center gap-2 font-medium text-foreground">
              <code className="font-mono">{p.name}</code>
              <span className="font-normal text-muted-foreground">{p.in}</span>
              {p.required && <span className="text-primary">required</span>}
            </span>
            <input
              className="h-8 rounded-md border bg-background px-2.5 font-mono text-[0.8rem] outline-none focus-visible:ring-2 focus-visible:ring-ring/50"
              spellCheck={false}
              value={f.params[p.name] ?? ""}
              onChange={(e) => update({ params: { ...f.params, [p.name]: e.target.value } })}
            />
          </label>
        ))}
        {op.body && (
          <label className="grid gap-1 text-xs">
            <span className="flex items-center justify-between font-medium text-foreground">
              <span>
                Body <span className="font-normal text-muted-foreground">application/json</span>
              </span>
              {bodyInvalid && <span className="text-[var(--delete)]">invalid JSON</span>}
            </span>
            <Textarea
              spellCheck={false}
              className="min-h-32 font-mono text-[0.8rem]"
              value={f.body}
              onChange={(e) => update({ body: e.target.value })}
            />
          </label>
        )}
        {op.secured && (
          <div className="flex flex-wrap items-center gap-2 text-xs text-muted-foreground">
            <label className="flex items-center gap-2">
              <input type="checkbox" checked={f.sendToken} onChange={(e) => update({ sendToken: e.target.checked })} className="accent-[var(--primary)]" />
              {token ? "Send my token" : "Send token (none set)"}
            </label>
            {!token && (
              <button type="button" onClick={() => setAuthOpen(true)} className="font-medium text-primary hover:underline">
                Authorize
              </button>
            )}
          </div>
        )}
      </div>

      <div className="px-4 pt-3 pb-4">
        <div className="mb-2 flex items-center gap-1 rounded-lg bg-muted p-0.5 text-xs">
          {LANGS.map(([key, label]) => (
            <button
              key={key}
              type="button"
              onClick={() => {
                update({ lang: key });
                setLang(key);
              }}
              className={cn(
                "flex-1 rounded-md px-2 py-1 font-medium transition-colors",
                f.lang === key ? "bg-card text-foreground shadow-sm" : "text-muted-foreground hover:text-foreground",
              )}
            >
              {label}
            </button>
          ))}
        </div>
        <CodeBlock code={snippet(f.lang, r)} title={f.lang === "curl" ? "request" : f.lang === "js" ? "request.js" : "request.py"} />
      </div>

      {res && (
        <div className="border-t px-4 py-4">
          <div className="mb-3 flex flex-wrap items-center gap-2">
            {res.ok ? (
              <>
                <StatusChip status={res.status} text={res.statusText} />
                <span className="text-xs text-muted-foreground">
                  {res.ms} ms · {new Blob([res.text]).size} B
                </span>
                <button type="button" onClick={() => setShowHeaders((s) => !s)} className="ml-auto text-xs text-primary hover:underline">
                  Headers ({res.headers.length})
                </button>
              </>
            ) : (
              <Chip tone="danger">Failed</Chip>
            )}
          </div>
          {res.ok ? (
            <>
              {showHeaders && <pre className="mb-3 overflow-x-auto rounded-lg border bg-code p-3 font-mono text-xs whitespace-pre-wrap">{res.headers.join("\n")}</pre>}
              {res.text ? (
                <CodeBlock code={prettyText(res.text)} lang={isJson(res.text) ? "json" : undefined} />
              ) : (
                <p className="text-sm text-muted-foreground">Empty body.</p>
              )}
            </>
          ) : (
            <p className="text-sm text-muted-foreground">
              The browser could not reach the server ({res.error}). Check the server URL under Authorize, and CORS if the API is on another origin.
            </p>
          )}
        </div>
      )}
    </div>
  );
}

function isJson(s: string): boolean {
  try {
    JSON.parse(s);
    return true;
  } catch {
    return false;
  }
}

function prettyText(s: string): string {
  try {
    return JSON.stringify(JSON.parse(s), null, 2);
  } catch {
    return s;
  }
}

export function ModelPage({ name }: { name: string }) {
  const { schemas } = useDocs();
  const schema = schemas[name];
  const example = useMemo(() => (schema ? JSON.stringify(exampleOf({ kind: "object", ref: name }, schemas), null, 2) : ""), [schema, name, schemas]);
  if (!schema) return <MissingPage />;
  return (
    <Frame>
      <p className="mb-2 text-xs font-semibold tracking-[0.18em] text-muted-foreground uppercase">Model</p>
      <h1 className="font-mono text-[2rem] font-semibold tracking-[-0.02em]">{schema.name}</h1>
      {schema.description && <p className="mt-3 text-[1.02rem] leading-relaxed text-muted-foreground">{schema.description}</p>}

      {schema.values.length > 0 && (
        <div className="mt-6 flex flex-wrap gap-1.5">
          {schema.values.map((v) => (
            <Chip key={v} className="font-mono">
              {v}
            </Chip>
          ))}
        </div>
      )}

      <div className="mt-10 space-y-10">
        {schema.properties.length > 0 && (
          <Section title="Properties">
            <FieldList items={schema.properties} seen={[name]} />
          </Section>
        )}
        {example && (
          <Section title="Example">
            <CodeBlock code={example} lang="json" />
          </Section>
        )}
      </div>
    </Frame>
  );
}
