import fs from "node:fs";
import path from "node:path";
import matter from "gray-matter";
import GithubSlugger from "github-slugger";
import { FLAT } from "./nav";

const ROOT = path.join(process.cwd(), "content");

export type Heading = { id: string; text: string; depth: 2 | 3 };

export function readDoc(slug: string) {
  const file = path.join(ROOT, `${slug}.mdx`);
  if (!fs.existsSync(file)) return null;
  const { data, content } = matter(fs.readFileSync(file, "utf8"));
  return { title: String(data.title ?? slug), description: String(data.description ?? ""), content };
}

/** h2/h3 headings with the same ids rehype-slug produces, ignoring code fences. */
export function headingsOf(content: string): Heading[] {
  const slugger = new GithubSlugger();
  const out: Heading[] = [];
  let fence = false;
  for (const line of content.split("\n")) {
    if (/^\s*```/.test(line)) { fence = !fence; continue; }
    if (fence) continue;
    const m = /^(#{2,3})\s+(.*?)\s*#*\s*$/.exec(line);
    if (!m) continue;
    const text = m[2].replace(/`/g, "").replace(/\[(.*?)\]\(.*?\)/g, "$1").replace(/[*_]/g, "");
    out.push({ id: slugger.slug(text), text, depth: m[1].length as 2 | 3 });
  }
  return out;
}

export function neighbours(slug: string) {
  const i = FLAT.findIndex((p) => p.slug === slug);
  return { prev: i > 0 ? FLAT[i - 1] : null, next: i >= 0 && i < FLAT.length - 1 ? FLAT[i + 1] : null, current: i >= 0 ? FLAT[i] : null };
}
