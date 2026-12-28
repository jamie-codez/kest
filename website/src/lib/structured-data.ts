import { SITE, absoluteUrl } from "./site";

/**
 * Schema.org data for one documentation page: what it is (a TechArticle) and where it sits (a breadcrumb trail
 * Google can show under the result). Each object is rendered as its own application/ld+json script.
 *
 * The trail is the site and the page itself. A sidebar section is a heading over a list of sibling articles, not a
 * page of its own, so it has no URL to link to. Linking it to its first article would mislabel that article as a parent.
 */
export function docPageJsonLd(input: { title: string; description: string; slug: string }) {
  const url = absoluteUrl(`/docs/${input.slug}`);
  const trail = [
    { name: SITE.name, item: SITE.url },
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
