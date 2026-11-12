import Link from "next/link";
import { ArrowLeft, ArrowRight } from "lucide-react";
import { ITEMS } from "@/lib/nav";

/** Previous / next in sidebar order: every sidebar entry is its own page, so this is simply the neighbouring entry. */
export function DocPager({ slug }: { slug: string }) {
  const i = ITEMS.findIndex((p) => p.slug === slug);
  if (i < 0) return null;
  const prev = i > 0 ? ITEMS[i - 1] : null, next = i < ITEMS.length - 1 ? ITEMS[i + 1] : null;
  return (
    <div className="mt-14 grid gap-3 border-t pt-6 sm:grid-cols-2">
      {prev ? (
        <Link href={`/docs/${prev.slug}`} className="group rounded-xl border p-4 transition hover:border-primary/50">
          <span className="flex items-center gap-1 text-xs text-muted-foreground"><ArrowLeft className="size-3" /> Previous · {prev.section}</span>
          <span className="mt-1 block font-medium group-hover:text-primary">{prev.title}</span>
        </Link>
      ) : <span />}
      {next ? (
        <Link href={`/docs/${next.slug}`} className="group rounded-xl border p-4 text-right transition hover:border-primary/50">
          <span className="flex items-center justify-end gap-1 text-xs text-muted-foreground">Next · {next.section} <ArrowRight className="size-3" /></span>
          <span className="mt-1 block font-medium group-hover:text-primary">{next.title}</span>
        </Link>
      ) : <span />}
    </div>
  );
}
