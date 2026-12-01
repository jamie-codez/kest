"use client";
import { useEffect, useRef, useState, type ReactNode } from "react";
import { ChevronDown, KeyRound, Laptop, Lock, Menu, Moon, Search, Sun } from "lucide-react";
import { cn } from "@/lib/utils";
import { useDocs } from "./provider";
import { useRoute, hrefOf, type Route } from "@/lib/route";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Sheet, SheetContent, SheetTitle } from "@/components/ui/sheet";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Command, CommandDialog, CommandEmpty, CommandGroup, CommandInput, CommandItem, CommandList } from "@/components/ui/command";
import { MethodBadge } from "./primitives";
import type { ThemeMode } from "@/lib/spec";

/** The logo: the developer's image if the theme names one, otherwise the site name. */
function Brand({ title, version }: { title: string; version: string }) {
  const { config } = useDocs();
  return (
    <a href="#/" className="flex min-w-0 items-center gap-2.5 no-underline">
      {config.logo ? (
        // eslint-disable-next-line @next/next/no-img-element
        <img src={config.logo} alt="" className="kest-logo" />
      ) : (
        <span className="grid size-7 shrink-0 place-items-center rounded-lg bg-primary text-[0.8rem] font-bold text-primary-foreground">
          {title.trim().charAt(0).toUpperCase() || "A"}
        </span>
      )}
      <span className="truncate text-[0.95rem] font-semibold tracking-tight text-foreground max-[420px]:hidden">{title}</span>
      {version && <span className="hidden rounded-md border px-1.5 py-px font-mono text-[0.68rem] text-muted-foreground sm:inline">v{version}</span>}
    </a>
  );
}

export function ThemeToggle() {
  const { mode, setMode } = useDocs();
  const order: ThemeMode[] = ["system", "light", "dark"];
  const next = order[(order.indexOf(mode) + 1) % order.length];
  const Icon = mode === "dark" ? Moon : mode === "light" ? Sun : Laptop;
  const label = mode === "system" ? "Colour scheme: follows the system" : mode === "light" ? "Colour scheme: light" : "Colour scheme: dark";
  return (
    <Button variant="ghost" size="icon" aria-label={`${label}. Switch to ${next}.`} title={label} onClick={() => setMode(next)}>
      <Icon className="size-4" />
    </Button>
  );
}

export function Header() {
  const { config, spec, token, server, setAuthOpen, setSearchOpen, setMobileNavOpen } = useDocs();
  const title = spec?.title ?? config.title;
  const version = spec?.version ?? config.version;
  const shownServer = server.replace(/^https?:\/\//, "");
  return (
    <header className="sticky top-0 z-40 border-b bg-background/80 backdrop-blur-xl supports-[backdrop-filter]:bg-background/70">
      <div className="flex h-14 items-center gap-3 px-4 sm:px-6">
        <Button variant="ghost" size="icon" className="shrink-0 lg:hidden" aria-label="Open navigation" onClick={() => setMobileNavOpen(true)}>
          <Menu className="size-5" />
        </Button>
        <Brand title={title} version={version} />

        <button
          type="button"
          onClick={() => setSearchOpen(true)}
          aria-label="Search"
          className="ml-auto flex h-8 shrink-0 items-center gap-2 rounded-lg border bg-muted/50 px-2 text-sm text-muted-foreground transition-colors hover:bg-muted hover:text-foreground sm:px-2.5 md:ml-6 md:w-72"
        >
          <Search className="size-3.5 shrink-0" />
          <span className="hidden flex-1 truncate text-left md:inline">Search…</span>
          <kbd className="hidden rounded border bg-background px-1 font-mono text-[0.65rem] md:inline">⌘K</kbd>
        </button>

        <div className="flex shrink-0 items-center gap-1.5 md:ml-0">
          <button
            type="button"
            onClick={() => setAuthOpen(true)}
            className={cn(
              "hidden h-8 items-center gap-2 rounded-lg border px-2.5 text-xs transition-colors hover:bg-muted sm:flex",
              token ? "border-[var(--get)]/40 text-[var(--get)]" : "text-muted-foreground",
            )}
            title="Set the server and the bearer token the Try-it panel sends"
          >
            <span className="max-w-[11rem] truncate font-mono">{shownServer}</span>
            <ChevronDown className="size-3" />
          </button>
          <Button variant={token ? "secondary" : "outline"} size="sm" onClick={() => setAuthOpen(true)} className="h-8 gap-1.5" aria-label={token ? "Authorized" : "Authorize"}>
            {token ? <KeyRound className="size-3.5" /> : <Lock className="size-3.5" />}
            <span className="hidden sm:inline">{token ? "Authorized" : "Authorize"}</span>
          </Button>
          <ThemeToggle />
        </div>
      </div>
    </header>
  );
}

function Group({ title, count, children, defaultOpen = true }: { title: string; count?: number; children: ReactNode; defaultOpen?: boolean }) {
  const [open, setOpen] = useState(defaultOpen);
  return (
    <div className="mt-4 first:mt-0">
      <button
        type="button"
        onClick={() => setOpen((o) => !o)}
        aria-expanded={open}
        className="flex w-full items-center justify-between rounded-md px-2 py-1 text-[0.72rem] font-semibold tracking-wider text-muted-foreground uppercase transition-colors hover:text-foreground"
      >
        <span className="truncate">{title}</span>
        <span className="flex items-center gap-1.5">
          {count !== undefined && <span className="font-normal normal-case tracking-normal">{count}</span>}
          <ChevronDown className={cn("size-3.5 transition-transform", !open && "-rotate-90")} />
        </span>
      </button>
      {open && <div className="mt-1 space-y-0.5">{children}</div>}
    </div>
  );
}

function NavLink({ to, active, children, onNavigate }: { to: Route; active: boolean; children: ReactNode; onNavigate?: () => void }) {
  const ref = useRef<HTMLAnchorElement>(null);
  // A deep link or a search result can open far down the sidebar: bring the current item into view.
  useEffect(() => {
    if (active) ref.current?.scrollIntoView({ block: "nearest" });
  }, [active]);
  return (
    <a
      ref={ref}
      href={hrefOf(to)}
      onClick={onNavigate}
      aria-current={active ? "page" : undefined}
      className={cn(
        "flex items-center gap-2 rounded-lg px-2.5 py-1.5 text-[0.84rem] leading-snug transition-colors",
        active ? "bg-sidebar-accent font-medium text-sidebar-accent-foreground" : "text-sidebar-foreground/80 hover:bg-sidebar-accent/60 hover:text-sidebar-accent-foreground",
      )}
    >
      {children}
    </a>
  );
}

/** The navigation tree: overview, guides, one group per tag, then the models. */
export function Sidebar({ onNavigate }: { onNavigate?: () => void }) {
  const { spec, schemas } = useDocs();
  const route = useRoute();
  const models = Object.keys(schemas).sort();
  const isOp = (id: string) => route.kind === "op" && route.id === id;
  return (
    <nav aria-label="API reference" className="text-sidebar-foreground">
      <NavLink to={{ kind: "home" }} active={route.kind === "home"} onNavigate={onNavigate}>
        Overview
      </NavLink>
      {spec && spec.pages.length > 0 && (
        <Group title="Guides" count={spec.pages.length}>
          {spec.pages.map((p, i) => (
            <NavLink key={i} to={{ kind: "guide", index: i }} active={route.kind === "guide" && route.index === i} onNavigate={onNavigate}>
              {p.title}
            </NavLink>
          ))}
        </Group>
      )}
      {spec?.tags.map((tag) => (
        <Group key={tag.name} title={tag.name} count={tag.operations.length}>
          {tag.operations.map((op) => (
            <NavLink key={op.id} to={{ kind: "op", id: op.id }} active={isOp(op.id)} onNavigate={onNavigate}>
              <MethodBadge method={op.method} className="min-w-[2.9rem] px-1 text-[0.6rem]" />
              <span className={cn("min-w-0 truncate", op.deprecated && "line-through opacity-60")}>{op.summary || op.name}</span>
            </NavLink>
          ))}
        </Group>
      ))}
      {models.length > 0 && (
        <Group title="Models" count={models.length} defaultOpen={false}>
          {models.map((name) => (
            <NavLink key={name} to={{ kind: "model", name }} active={route.kind === "model" && route.name === name} onNavigate={onNavigate}>
              <span className="font-mono text-[0.8rem]">{name}</span>
            </NavLink>
          ))}
        </Group>
      )}
    </nav>
  );
}

export function MobileNav() {
  const { mobileNavOpen, setMobileNavOpen, config, spec } = useDocs();
  return (
    <Sheet open={mobileNavOpen} onOpenChange={setMobileNavOpen}>
      <SheetContent side="left" className="w-[18rem] overflow-y-auto p-4">
        <SheetTitle className="sr-only">Navigation</SheetTitle>
        <div className="mb-4 px-1 text-sm font-semibold">{spec?.title ?? config.title}</div>
        <Sidebar onNavigate={() => setMobileNavOpen(false)} />
      </SheetContent>
    </Sheet>
  );
}

export function AuthDialog() {
  const { authOpen, setAuthOpen, token, server, saveAuth } = useDocs();
  const [tok, setTok] = useState(token);
  const [srv, setSrv] = useState(server);
  return (
    <Dialog
      open={authOpen}
      onOpenChange={(open) => {
        if (open) {
          setTok(token);
          setSrv(server);
        }
        setAuthOpen(open);
      }}
    >
      <DialogContent className="sm:max-w-md">
        <DialogHeader>
          <DialogTitle>Authorize</DialogTitle>
          <DialogDescription>
            The Try-it panel sends the token as <code className="font-mono">Authorization: Bearer …</code>. It is stored in this browser only.
          </DialogDescription>
        </DialogHeader>
        <form
          className="grid gap-4"
          onSubmit={(e) => {
            e.preventDefault();
            saveAuth(tok, srv);
            setAuthOpen(false);
          }}
        >
          <label className="grid gap-1.5 text-sm font-medium">
            Bearer token
            <Input type="password" autoComplete="off" spellCheck={false} placeholder="Paste a token" value={tok} onChange={(e) => setTok(e.target.value)} autoFocus />
          </label>
          <label className="grid gap-1.5 text-sm font-medium">
            <span>
              Server URL <span className="font-normal text-muted-foreground">where requests are sent</span>
            </span>
            <Input type="text" spellCheck={false} value={srv} onChange={(e) => setSrv(e.target.value)} />
          </label>
          <DialogFooter className="gap-2 sm:justify-between">
            <Button type="button" variant="outline" onClick={() => { setTok(""); saveAuth("", srv); setAuthOpen(false); }}>
              Clear token
            </Button>
            <Button type="submit">Save</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}

export function SearchDialog() {
  const { searchOpen, setSearchOpen, spec, schemas } = useDocs();
  const go = (to: Route) => {
    setSearchOpen(false);
    window.location.hash = hrefOf(to).slice(1);
  };
  const models = Object.keys(schemas).sort();
  return (
    <CommandDialog open={searchOpen} onOpenChange={setSearchOpen} title="Search" description="Find an endpoint, model or guide" className="sm:max-w-xl">
      <Command>
      <CommandInput placeholder="Search endpoints, models and guides…" />
      <CommandList className="max-h-[60vh]">
        <CommandEmpty>Nothing matches.</CommandEmpty>
        {spec && spec.pages.length > 0 && (
          <CommandGroup heading="Guides">
            {spec.pages.map((p, i) => (
              <CommandItem key={`page-${i}`} value={`guide ${p.title}`} keywords={[p.markdown.slice(0, 400)]} onSelect={() => go({ kind: "guide", index: i })}>
                {p.title}
              </CommandItem>
            ))}
          </CommandGroup>
        )}
        {spec?.tags.map((tag) => (
          <CommandGroup key={tag.name} heading={tag.name}>
            {tag.operations.map((op) => (
              <CommandItem
                key={op.id}
                value={`${op.method} ${op.path} ${op.summary} ${op.name}`}
                keywords={[op.description, op.roles.join(" "), tag.name]}
                onSelect={() => go({ kind: "op", id: op.id })}
              >
                <MethodBadge method={op.method} className="min-w-[2.9rem] px-1 text-[0.6rem]" />
                <span className="truncate">{op.summary || op.name}</span>
                <span className="ml-auto truncate font-mono text-xs text-muted-foreground">{op.path}</span>
              </CommandItem>
            ))}
          </CommandGroup>
        ))}
        {models.length > 0 && (
          <CommandGroup heading="Models">
            {models.map((name) => (
              <CommandItem key={name} value={`model ${name} ${schemas[name].properties.map((p) => p.name).join(" ")}`} onSelect={() => go({ kind: "model", name })}>
                <span className="font-mono">{name}</span>
              </CommandItem>
            ))}
          </CommandGroup>
        )}
      </CommandList>
      </Command>
    </CommandDialog>
  );
}

export function Shell({ children }: { children: ReactNode }) {
  return (
    <div className="kest-glow min-h-screen">
      <Header />
      <div className="mx-auto flex max-w-[1560px]">
        <aside className="sticky top-14 hidden h-[calc(100vh-3.5rem)] w-[17rem] shrink-0 overflow-y-auto border-r border-sidebar-border bg-sidebar/60 px-3 py-5 lg:block xl:w-[18.5rem]">
          <Sidebar />
        </aside>
        <main className="min-w-0 flex-1">{children}</main>
      </div>
      <MobileNav />
      <AuthDialog />
      <SearchDialog />
    </div>
  );
}
