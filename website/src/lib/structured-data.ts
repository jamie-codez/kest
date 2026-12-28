import { NAV } from "./nav";
import { SITE, absoluteUrl } from "./site";

/**
 * Schema.org data for one documentation page: what it is (a TechArticle) and where it sits (a breadcrumb trail
 * Google can show under the result). Each object is rendered as its own application/ld+json script.
 */
export function docPageJsonLd(input: { title: string; description: string; slug: string; section: string }) {
  const url = absoluteUrl(`/docs/${input.slug}`);
  const sectionFirst = NAV.find((s) => s.title === input.section)?.items[0]?.slug;
  const trail = [
    { name: SITE.name, item: SITE.url },
    ...(sectionFirst ? [{ name: input.section, item: absoluteUrl(`/docs/${sectionFirst}`) }] : []),
    { name: input.title, item: url },
  ];
  return [
    {
      "@context": "https://schema.org",
      "@type": "TechArticle",
      headline: input.title,
      description: input.description || SITE.description,
      url,
      mainEntityOfPage: url,
      inLanguage: "en",
      author: { "@type": "Person", name: SITE.author.handle, url: SITE.author.github },
      publisher: { "@type": "Organization", name: SITE.name, url: SITE.url },
      isPartOf: { "@type": "WebSite", name: SITE.name, url: SITE.url },
    },
    {
      "@context": "https://schema.org",
      "@type": "BreadcrumbList",
      itemListElement: trail.map((step, i) => ({ "@type": "ListItem", position: i + 1, name: step.name, item: step.item })),
    },
  ];
}
