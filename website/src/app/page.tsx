import Link from "next/link";
import { Activity, ArrowRight, Boxes, Database, LifeBuoy, Lock, Network, ShieldCheck, Sparkles, Terminal } from "lucide-react";
import { SiteHeader } from "@/components/site-header";
import { AuthorCredit } from "@/components/author-credit";
import { SITE } from "@/lib/site";
import { LogoMark } from "@/components/logo";
import { buttonVariants } from "@/components/ui/button";
import { codeToHtml } from "shiki";
import { CodeTabs } from "@/components/code-tabs";
import { HERO_SAMPLES } from "@/lib/hero-code";

const FEATURES = [
  { icon: ShieldCheck, title: "Wiring checked at build time", body: "A KSP processor reads your modules and fails the build on a missing provider, a cycle or an unexported dependency. No reflection at start-up, and circular dependencies have explicit escape hatches (ForwardRef, forwardImports)." },
  { icon: Boxes, title: "The NestJS vocabulary", body: "Modules, providers, controllers, guards, interceptors, pipes, filters and a built-in exception handler, with the same ideas and almost the same names." },
  { icon: Database, title: "ORM on three databases", body: "One generated mapper serves PostgreSQL, MySQL and MongoDB: relations, migrations, transactions, page and cursor pagination, a typed query DSL." },
  { icon: Network, title: "REST, GraphQL, WebSockets, gRPC", body: "OpenAPI docs with a sandbox, schema-first or code-first GraphQL with federation, WebSockets with a Redis adapter, and microservices over six transports." },
  { icon: LifeBuoy, title: "Built for production", body: "Circuit breakers, idempotency keys, a transactional outbox, durable workflows, distributed locks, webhooks and health checks, with guides that explain each one." },
  { icon: Activity, title: "Observable from day one", body: "Metrics, traces and logs to Grafana's LGTM stack, errors to Sentry from every component, a live dashboard and ready-made alert rules." },
  { icon: Lock, title: "Security included", body: "JWT, API keys, social login with Google, Apple, Microsoft, X, Facebook and GitHub, CSRF, rate limiting, hashing and encryption." },
  { icon: Sparkles, title: "AI ready", body: "Call models, give them your methods as tools, build agents and search by meaning, or serve your app to assistants over MCP." },
  { icon: Terminal, title: "Kotlin, Java and a CLI", body: "Install the kest tool, generate a project and resources, or start from plain Gradle. Releases are automatic from Conventional Commits." },
];

export default async function Home() {
  const samples = await Promise.all(HERO_SAMPLES.map(async (x) => ({
    id: x.id, label: x.label,
    html: await codeToHtml(x.code, { lang: x.lang, themes: { light: "github-light", dark: "github-dark" }, defaultColor: false }),
  })));
  return (
    <>
      <SiteHeader />
      <main>
        <section className="relative overflow-hidden border-b">
          <div className="pointer-events-none absolute inset-0 -z-10 bg-[radial-gradient(60rem_30rem_at_50%_-10%,color-mix(in_oklch,var(--primary)_14%,transparent),transparent)]" />
          <div className="mx-auto max-w-4xl px-6 py-20 text-center sm:py-28">
            <LogoMark className="mx-auto mb-6 size-16 drop-shadow-lg" />
            <span className="inline-flex items-center rounded-full border bg-card px-3 py-1 font-mono text-xs text-muted-foreground">JDK 21 · Kotlin, Java, Scala, Groovy, Clojure</span>
            <h1 className="mt-6 text-4xl font-bold tracking-tight sm:text-6xl">A NestJS-style framework<br /><span className="text-primary">for the JVM</span></h1>
            <p className="mx-auto mt-6 max-w-2xl text-lg text-muted-foreground">Modules, dependency injection and controllers, wired at compile time by a KSP processor instead of discovered through reflection at startup.</p>
            <div className="mt-9 flex flex-wrap justify-center gap-3">
              <Link href="/docs/getting-started" className={buttonVariants({ size: "lg" })}>Get started <ArrowRight className="size-4" /></Link>
              <Link href="/docs/reference/roadmap" className={buttonVariants({ size: "lg", variant: "outline" })}>Roadmap</Link>
            </div>
            <CodeTabs samples={samples} />
          </div>
        </section>
        <section className="mx-auto max-w-6xl px-6 py-20">
          <div className="grid gap-5 sm:grid-cols-2 lg:grid-cols-3">
            {FEATURES.map((f) => (
              <div key={f.title} className="rounded-2xl border bg-card p-6 transition hover:border-primary/40">
                <div className="mb-4 grid size-10 place-items-center rounded-xl bg-accent text-accent-foreground"><f.icon className="size-5" /></div>
                <h3 className="font-semibold">{f.title}</h3>
                <p className="mt-2 text-sm leading-relaxed text-muted-foreground">{f.body}</p>
              </div>
            ))}
          </div>
        </section>
        <footer className="border-t px-4 py-12 text-center">
          <AuthorCredit variant="footer" />
          <p className="mt-8 text-xs text-muted-foreground">
            Kest {SITE.version} · {SITE.license} license · built with Next.js
          </p>
        </footer>
      </main>
    </>
  );
}
