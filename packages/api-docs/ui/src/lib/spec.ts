// The shapes io.kest.apidocs writes to spec.json (see Spec.kt) and to the page's config (see Docs.kt).

export type TypeRef = {
  kind: "string" | "integer" | "number" | "boolean" | "object" | "array" | "map" | "enum" | "any" | (string & {});
  format?: string;
  ref?: string;
  item?: TypeRef;
  values?: string[];
  nullable?: boolean;
};

export type ParamDoc = {
  name: string;
  in: "path" | "query" | "header" | (string & {});
  type: TypeRef;
  required: boolean;
  description: string;
  example: string;
};

export type BodyDoc = { type: TypeRef; description: string; example: string };

export type ResponseDoc = { status: number; description: string; type: TypeRef | null };

export type PropDoc = {
  name: string;
  type: TypeRef;
  required: boolean;
  description: string;
  example: string;
  constraints: string[];
};

export type SchemaDoc = { name: string; description: string; properties: PropDoc[]; values: string[] };

export type Operation = {
  id: string;
  method: string;
  path: string;
  name: string;
  summary: string;
  description: string;
  deprecated: boolean;
  secured: boolean;
  roles: string[];
  decorators: string[];
  params: ParamDoc[];
  body: BodyDoc | null;
  responses: ResponseDoc[];
  /** Added by the page: the tag the operation belongs to. */
  tag?: string;
};

export type Tag = { name: string; description: string; operations: Operation[] };

export type GuidePage = { title: string; markdown: string };

export type ApiSpec = {
  title: string;
  version: string;
  description: string;
  pages: GuidePage[];
  tags: Tag[];
  schemas: Record<string, SchemaDoc>;
  securitySchemes?: Record<string, Record<string, unknown>>;
};

export type ThemeMode = "system" | "light" | "dark";

export type KestConfig = {
  title: string;
  version: string;
  /** Where the server mounted the site, e.g. "/docs". */
  base: string;
  mode: ThemeMode;
  logo: string | null;
};

export function readConfig(): KestConfig {
  const fallback: KestConfig = { title: "API Reference", version: "", base: "", mode: "system", logo: null };
  try {
    const el = document.getElementById("kest-config");
    return el?.textContent ? { ...fallback, ...(JSON.parse(el.textContent) as Partial<KestConfig>) } : fallback;
  } catch {
    return fallback;
  }
}
