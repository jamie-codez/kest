/** A readable name for one declared security scheme, as the OpenAPI export describes it. */
export function describeScheme(s: Record<string, unknown>): string {
  const type = String(s.type ?? "");
  if (type === "http") return s.scheme === "basic" ? "Basic" : "Bearer token";
  if (type === "apiKey") return `API key (${String(s.in ?? "header")} ${String(s.name ?? "")})`.trim();
  if (type === "oauth2") return "OAuth 2.0";
  if (type === "openIdConnect") return "OpenID Connect";
  return type || "Custom";
}
