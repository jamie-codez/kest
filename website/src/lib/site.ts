// The site's identity for search engines and social previews. Keep the URL in sync with the domain in wrangler.jsonc.
export const SITE = {
  name: "Kest",
  url: "https://kest.rokenite.com",
  title: "Kest: a NestJS-style framework for the JVM",
  description:
    "Kest is a NestJS-style framework for Kotlin and Java: modules, dependency injection and controllers wired at compile time, with REST, GraphQL, WebSockets, gRPC, an ORM, security and observability built in.",
  locale: "en_US",
  keywords: [
    "Kest", "Kotlin framework", "Java framework", "JVM framework", "NestJS for Kotlin", "NestJS for Java",
    "dependency injection", "compile-time dependency injection", "KSP", "REST API", "GraphQL", "gRPC", "WebSockets",
    "microservices", "ORM", "backend framework", "API documentation",
  ],
  repository: "https://github.com/jamie-codez/kest",
  /** The person who created and maintains Kest. Shown by `AuthorCredit`; the avatar comes from the GitHub profile. */
  author: {
    handle: "jamie-codez",
    role: "Creator & maintainer",
    github: "https://github.com/jamie-codez",
    website: "https://www.jamesomondi.dev/",
  },
  license: "Apache-2.0",
  version: "2.3.0",
} as const;

/** The absolute address of a path on this site. */
export function absoluteUrl(path: string): string {
  return new URL(path, SITE.url).toString();
}
