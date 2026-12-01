import type { ApiSpec, Operation, ParamDoc, SchemaDoc, TypeRef } from "./spec";

export const SAMPLE_UUID = "3fa85f64-5717-4562-b3fc-2c963f66afa6";

/** An example value for a type, built from its schema. Object references expand one level at a time. */
export function exampleOf(t: TypeRef | null | undefined, schemas: ApiSpec["schemas"], seen: string[] = []): unknown {
  if (!t) return null;
  switch (t.kind) {
    case "string":
      if (t.format === "uuid") return SAMPLE_UUID;
      if (t.format === "date-time") return new Date().toISOString();
      if (t.format === "date") return new Date().toISOString().slice(0, 10);
      if (t.format === "byte") return "AAAA";
      return "string";
    case "integer":
      return 0;
    case "number":
      return t.format === "decimal" ? 9.99 : 0;
    case "boolean":
      return true;
    case "enum":
      return t.values?.[0] ?? "string";
    case "array":
      return [exampleOf(t.item, schemas, seen)];
    case "map":
      return { key: exampleOf(t.item, schemas, seen) };
    case "object": {
      const s = t.ref ? schemas[t.ref] : undefined;
      if (!s || !t.ref || seen.includes(t.ref)) return {};
      const next = [...seen, t.ref];
      const out: Record<string, unknown> = {};
      for (const p of s.properties) {
        out[p.name] = p.example ? parseLoose(p.example) : exampleOf(p.type, schemas, next);
      }
      return out;
    }
    default:
      return {};
  }
}

function parseLoose(s: string): unknown {
  try {
    return JSON.parse(s);
  } catch {
    return s;
  }
}

/** The value the sandbox starts with for a path, query or header parameter. */
export function scalarSample(p: ParamDoc): string {
  if (p.example) return p.example;
  const t = p.type;
  if (t.kind === "string" && t.format === "uuid") return SAMPLE_UUID;
  if (t.kind === "integer") return "1";
  if (t.kind === "enum") return t.values?.[0] ?? "";
  if (t.kind === "boolean") return "true";
  return "";
}

/** The schema name behind a type, looking through arrays and maps. */
export function refOf(t: TypeRef | null | undefined, schemas: ApiSpec["schemas"]): string | null {
  let cur: TypeRef | undefined = t ?? undefined;
  while (cur && (cur.kind === "array" || cur.kind === "map")) cur = cur.item;
  return cur && cur.kind === "object" && cur.ref && schemas[cur.ref] ? cur.ref : null;
}

/** Readable type label, e.g. `string <uuid>`, `Order[]`, `map<string, int>`. */
export function typeLabel(t: TypeRef | null | undefined): string {
  if (!t) return "void";
  let s: string;
  switch (t.kind) {
    case "object":
      s = t.ref ?? "object";
      break;
    case "array":
      s = `${typeLabel(t.item)}[]`;
      break;
    case "map":
      s = `map<string, ${typeLabel(t.item)}>`;
      break;
    case "enum":
      s = `enum`;
      break;
    default:
      s = t.format ? `${t.kind} <${t.format}>` : t.kind;
  }
  return t.nullable ? `${s} | null` : s;
}

export function schemaExample(schema: SchemaDoc, schemas: ApiSpec["schemas"]): unknown {
  return exampleOf({ kind: "object", ref: schema.name }, schemas);
}

/** A body example, pretty-printed as JSON. */
export function bodyText(op: Operation, schemas: ApiSpec["schemas"]): string | null {
  if (!op.body) return null;
  if (op.body.example) {
    try {
      return JSON.stringify(JSON.parse(op.body.example), null, 2);
    } catch {
      return op.body.example;
    }
  }
  return JSON.stringify(exampleOf(op.body.type, schemas), null, 2);
}
