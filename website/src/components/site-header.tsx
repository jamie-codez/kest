"use client";
import { useState } from "react";
import Link from "next/link";
import { Menu } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Sheet, SheetContent, SheetTitle } from "@/components/ui/sheet";
import { Logo } from "./logo";
import { SearchDialog } from "./search-dialog";
import { SidebarNav } from "./sidebar-nav";
import { ThemeToggle } from "./theme-toggle";
import { SITE } from "@/lib/site";

export function SiteHeader({ docs = false }: { docs?: boolean }) {
  const [open, setOpen] = useState(false);
  return (
    <header className="sticky top-0 z-40 border-b bg-background/80 backdrop-blur-md">
      <div className="mx-auto flex h-14 max-w-[90rem] items-center gap-3 px-4 sm:px-6">
        {docs && (
          <Button variant="ghost" size="icon" className="lg:hidden" aria-label="Menu" onClick={() => setOpen(true)}>
            <Menu className="size-5" />
          </Button>
        )}
        <Logo />
        <nav className="ml-6 hidden items-center gap-1 text-sm md:flex">
          <Link href="/docs/introduction" className="rounded-md px-3 py-1.5 text-muted-foreground hover:text-foreground">Docs</Link>
          <Link href="/docs/reference/packages" className="rounded-md px-3 py-1.5 text-muted-foreground hover:text-foreground">Packages</Link>
          <Link href="/docs/reference/roadmap" className="rounded-md px-3 py-1.5 text-muted-foreground hover:text-foreground">Roadmap</Link>
        </nav>
        <div className="ml-auto flex items-center gap-2">
          <a
            href={SITE.repository}
            target="_blank"
            rel="noopener noreferrer"
            aria-label="Kest on GitHub"
            className="hidden rounded-md p-2 text-muted-foreground hover:text-foreground sm:inline-flex"
          >
            <svg viewBox="0 0 24 24" className="size-5" fill="currentColor" aria-hidden="true">
              <path d="M12 .5C5.65.5.5 5.65.5 12c0 5.08 3.29 9.39 7.86 10.91.58.1.79-.25.79-.56v-2c-3.2.7-3.87-1.54-3.87-1.54-.52-1.33-1.28-1.68-1.28-1.68-1.04-.71.08-.7.08-.7 1.15.08 1.76 1.18 1.76 1.18 1.03 1.76 2.69 1.25 3.35.96.1-.74.4-1.25.73-1.54-2.55-.29-5.24-1.28-5.24-5.69 0-1.26.45-2.28 1.18-3.09-.12-.29-.51-1.46.11-3.05 0 0 .97-.31 3.17 1.18a11 11 0 0 1 5.78 0c2.2-1.49 3.17-1.18 3.17-1.18.63 1.59.23 2.76.11 3.05.74.81 1.18 1.83 1.18 3.09 0 4.42-2.69 5.39-5.25 5.68.41.36.78 1.06.78 2.14v3.17c0 .31.21.67.8.56C20.71 21.39 24 17.08 24 12 24 5.65 18.35.5 12 .5z" />
            </svg>
          </a>
          <a
            href={SITE.author.url}
            target="_blank"
            rel="noopener noreferrer"
            className="hidden rounded-md px-2 py-1.5 text-sm text-muted-foreground hover:text-foreground sm:inline-flex"
          >
            {SITE.author.name}
          </a>
          <SearchDialog />
          <ThemeToggle />
        </div>
      </div>
      <Sheet open={open} onOpenChange={setOpen}>
        <SheetContent side="left" className="w-72 overflow-y-auto p-4">
          <SheetTitle className="sr-only">Navigation</SheetTitle>
          <div className="mb-6"><Logo /></div>
          <SidebarNav onNavigate={() => setOpen(false)} />
        </SheetContent>
      </Sheet>
    </header>
  );
}
