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
