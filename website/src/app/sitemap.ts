import type { MetadataRoute } from "next";
import { FLAT } from "@/lib/nav";
import { SITE, absoluteUrl } from "@/lib/site";

// Written to /sitemap.xml at build time. Pages still marked as todo or not applicable are left out: they are status pages, not documentation.
export const dynamic = "force-static";

export default function sitemap(): MetadataRoute.Sitemap {
  const built = new Date();
  const docs = FLAT.filter((p) => p.status !== "todo" && p.status !== "na").map((p) => ({
    url: absoluteUrl(`/docs/${p.slug}`),
    lastModified: built,
    changeFrequency: "monthly" as const,
    priority: 0.7,
  }));
  return [{ url: SITE.url, lastModified: built, changeFrequency: "weekly", priority: 1 }, ...docs];
}
