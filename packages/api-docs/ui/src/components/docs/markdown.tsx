"use client";
import type { ReactNode } from "react";
import Markdown, { type Components } from "react-markdown";
import remarkGfm from "remark-gfm";
import { CodeBlock } from "./primitives";
import { Link } from "./link";
import type { Route } from "@/lib/route";

/** Text inside a React node, for code blocks rendered from markdown. */
function textOf(node: ReactNode): string {
  if (node == null || typeof node === "boolean") return "";
  if (typeof node === "string" || typeof node === "number") return String(node);
  if (Array.isArray(node)) return node.map(textOf).join("");
  if (typeof node === "object" && "props" in node) return textOf((node as { props: { children?: ReactNode } }).props.children);
  return "";
}

export function slugify(s: string): string {
  return s
    .toLowerCase()
    .replace(/[^\p{L}\p{N}\s-]/gu, "")
    .trim()
    .replace(/\s+/g, "-");
}

const components: Components = {
  h1: ({ children }) => <h1 id={slugify(textOf(children))}>{children}</h1>,
  h2: ({ children }) => <h2 id={slugify(textOf(children))}>{children}</h2>,
  h3: ({ children }) => <h3 id={slugify(textOf(children))}>{children}</h3>,
  h4: ({ children }) => <h4 id={slugify(textOf(children))}>{children}</h4>,
  pre: ({ children }) => {
    const child = Array.isArray(children) ? children[0] : children;
    const cls = (child as { props?: { className?: string } })?.props?.className ?? "";
    const lang = /language-(\w+)/.exec(cls)?.[1] ?? "";
    return <CodeBlock code={textOf(children).replace(/\n$/, "")} lang={lang || undefined} />;
  },
  a: ({ href, children }) => {
    const url = href;
    if (url && url.startsWith("#/")) {
      const hash = url.slice(1);
      const [kind, ...rest] = hash.split("/").filter(Boolean);
      const arg = decodeURIComponent(rest.join("/"));
      const route: Route | null =
        kind === "op" ? { kind: "op", id: arg } : kind === "tag" ? { kind: "tag", name: arg } : kind === "model" ? { kind: "model", name: arg } : null;
      if (route) return <Link to={route}>{children}</Link>;
    }
    return <a href={url} target={url && /^https?:/.test(url) ? "_blank" : undefined} rel={url && /^https?:/.test(url) ? "noreferrer" : undefined}>{children}</a>;
  },
  table: ({ children }) => (
    <div className="table-wrap">
      <table>{children}</table>
    </div>
  ),
};

/** Markdown from the developer's guides and descriptions. Raw HTML is not rendered. */
export function Prose({ source, className }: { source: string; className?: string }) {
  return (
    <div className={`prose-kest ${className ?? ""}`}>
      <Markdown remarkPlugins={[remarkGfm]} components={components}>
        {source}
      </Markdown>
    </div>
  );
}
