import Link from "next/link";
import { ArrowRight, Boxes, Database, Gauge, Network, ShieldCheck, Workflow } from "lucide-react";
import { SiteHeader } from "@/components/site-header";
import { LogoMark } from "@/components/logo";
import { buttonVariants } from "@/components/ui/button";

const FEATURES = [
  { icon: ShieldCheck, title: "Wiring checked at build time", body: "A KSP processor reads your modules and fails the build on a missing provider, a cycle or an unexported dependency. No reflection at runtime." },
  { icon: Boxes, title: "The NestJS vocabulary", body: "Modules, providers, controllers, guards, interceptors, pipes and filters, with the same ideas and almost the same names." },
  { icon: Database, title: "ORM on three databases", body: "One generated mapper serves PostgreSQL, MySQL and MongoDB. Relations, cascades, lazy properties, migrations and atomic writes." },
  { icon: Network, title: "Messaging included", body: "TCP, Redis, NATS, MQTT, RabbitMQ, Kafka and gRPC behind one handler model, plus WebSockets, queues and CQRS." },
  { icon: Gauge, title: "Measured, not claimed", body: "A load generator ships with the repo. The numbers, including the ones that are not flattering, are on the benchmarks page." },
  { icon: Workflow, title: "Kotlin and Java", body: "Records, plain classes and Java annotations work for entities, DTOs, controllers and guards." },
];

export default function Home() {
  return (
    <>
      <SiteHeader />
      <main>
        <section className="relative overflow-hidden border-b">
          <div className="pointer-events-none absolute inset-0 -z-10 bg-[radial-gradient(60rem_30rem_at_50%_-10%,color-mix(in_oklch,var(--primary)_14%,transparent),transparent)]" />
          <div className="mx-auto max-w-4xl px-6 py-20 text-center sm:py-28">
            <LogoMark className="mx-auto mb-6 size-16 drop-shadow-lg" />
            <span className="inline-flex items-center rounded-full border bg-card px-3 py-1 font-mono text-xs text-muted-foreground">0.1.0-SNAPSHOT · JDK 21 · Kotlin + Java</span>
            <h1 className="mt-6 text-4xl font-bold tracking-tight sm:text-6xl">A NestJS-style framework<br /><span className="text-primary">for the JVM</span></h1>
            <p className="mx-auto mt-6 max-w-2xl text-lg text-muted-foreground">Modules, dependency injection and controllers, wired at compile time by a KSP processor instead of discovered through reflection at startup.</p>
            <div className="mt-9 flex flex-wrap justify-center gap-3">
              <Link href="/docs/getting-started" className={buttonVariants({ size: "lg" })}>Get started <ArrowRight className="size-4" /></Link>
              <Link href="/docs/reference/gaps" className={buttonVariants({ size: "lg", variant: "outline" })}>What is not built yet</Link>
            </div>
            <pre className="mx-auto mt-14 max-w-2xl overflow-x-auto rounded-xl border bg-card p-5 text-left font-mono text-[0.8rem] leading-relaxed shadow-sm"><code>{`@Controller("/users")
class UserController(private val users: UserService) {

    @Post
    fun create(@Body body: CreateUserDto): UserDto = users.register(body)

    @Get("/{id}")
    fun get(@Param id: String): UserDto =
        users.find(id) ?: throw NotFoundException("user $id not found")
}

@Module(providers = [UserService::class], controllers = [UserController::class])
class UsersModule`}</code></pre>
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
        <footer className="border-t py-8 text-center text-sm text-muted-foreground">Kest documentation · built with Next.js</footer>
      </main>
    </>
  );
}
