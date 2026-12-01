import type { Operation } from "./spec";
import { scalarSample } from "./examples";
import type { ApiSpec } from "./spec";

export type Lang = "curl" | "js" | "py";

/** What the Try-it form holds for one operation. Kept while you browse, per operation. */
export type Form = {
  params: Record<string, string>;
  body: string;
  sendToken: boolean;
  lang: Lang;
};

export type PreparedRequest = {
  method: string;
  url: string;
  headers: Record<string, string>;
  body: string | null;
};

export type SendResult =
  | { ok: true; status: number; statusText: string; headers: string[]; text: string; ms: number }
  | { ok: false; error: string; ms: number };

export function initialForm(op: Operation, schemas: ApiSpec["schemas"], body: string | null): Form {
  const params: Record<string, string> = {};
  op.params.forEach((p) => (params[p.name] = scalarSample(p)));
  void schemas;
  return { params, body: body ?? "", sendToken: true, lang: "curl" };
}

export function buildRequest(op: Operation, form: Form, server: string, token: string): PreparedRequest {
  const path = op.path.replace(/\{([^}]+)\}/g, (_m, name: string) => encodeURIComponent(form.params[name] ?? ""));
  const query: string[] = [];
  const headers: Record<string, string> = {};
  for (const p of op.params) {
    const v = form.params[p.name];
    if (v === undefined || v === "") continue;
    if (p.in === "query") query.push(`${encodeURIComponent(p.name)}=${encodeURIComponent(v)}`);
    if (p.in === "header") headers[p.name] = v;
  }
  const url = server.replace(/\/+$/, "") + path + (query.length ? `?${query.join("&")}` : "");
  let body: string | null = null;
  if (op.body) {
    headers["Content-Type"] = "application/json";
    body = form.body;
  }
  if (form.sendToken && token) headers["Authorization"] = `Bearer ${token}`;
  return { method: op.method, url, headers, body };
}

function prettyOrRaw(s: string): string {
  try {
    return JSON.stringify(JSON.parse(s), null, 2);
  } catch {
    return s;
  }
}

function pyStr(s: string): string {
  return `'${s.replace(/\\/g, "\\\\").replace(/'/g, "\\'").replace(/\n/g, "\\n")}'`;
}

/** The request as code, in the chosen language. */
export function snippet(lang: Lang, r: PreparedRequest): string {
  const headerEntries = Object.entries(r.headers);
  if (lang === "curl") {
    const parts = [`curl -X ${r.method} '${r.url}'`];
    for (const [k, v] of headerEntries) parts.push(`  -H '${k}: ${v.replace(/'/g, "'\\''")}'`);
    if (r.body) parts.push(`  -d '${r.body.replace(/'/g, "'\\''")}'`);
    return parts.join(" \\\n");
  }
  if (lang === "js") {
    const opts = [`  method: '${r.method}'`];
    if (headerEntries.length) opts.push(`  headers: ${JSON.stringify(r.headers, null, 2).replace(/\n/g, "\n  ")}`);
    if (r.body) opts.push(`  body: JSON.stringify(${prettyOrRaw(r.body).replace(/\n/g, "\n  ")})`);
    return `const res = await fetch('${r.url}', {\n${opts.join(",\n")}\n});\nconsole.log(res.status, await res.json());`;
  }
  const args = [pyStr(r.method), pyStr(r.url)];
  if (headerEntries.length) args.push(`headers={${headerEntries.map(([k, v]) => `${pyStr(k)}: ${pyStr(v)}`).join(", ")}}`);
  if (r.body) args.push(`data=${pyStr(r.body)}`);
  return ["import requests", "", "res = requests.request(", ...args.map((a, i) => `    ${a}${i < args.length - 1 ? "," : ""}`), ")", "print(res.status_code, res.text)"].join("\n");
}

/** Sends the request from the browser. Failures (CORS, unreachable host) come back as a result, not a throw. */
export async function send(r: PreparedRequest): Promise<SendResult> {
  const started = performance.now();
  try {
    const res = await fetch(r.url, {
      method: r.method,
      headers: r.headers,
      body: r.body ?? undefined,
    });
    const text = await res.text();
    const headers: string[] = [];
    res.headers.forEach((v, k) => headers.push(`${k}: ${v}`));
    return { ok: true, status: res.status, statusText: res.statusText, headers, text, ms: Math.round(performance.now() - started) };
  } catch (e) {
    return { ok: false, error: e instanceof Error ? e.message : String(e), ms: Math.round(performance.now() - started) };
  }
}
