// Builds public/search-index.json from content/**/*.mdx (title, section, headings, plain text) for the in-browser search.
import fs from "node:fs";
import path from "node:path";
import matter from "gray-matter";

const root = path.join(process.cwd(), "content");
const navSrc = fs.readFileSync(path.join(process.cwd(), "src/lib/nav.ts"), "utf8");
const sections = [...navSrc.matchAll(/title: "([^"]+)", items: \[([\s\S]*?)\] \}/g)].map((m) => ({
  title: m[1], slugs: [...m[2].matchAll(/slug: "([^"]+)"/g)].map((x) => x[1]),
}));
const entries = [];
for (const s of sections) for (const slug of s.slugs) {
  const file = path.join(root, `${slug}.mdx`);
  if (!fs.existsSync(file)) continue;
  const { data, content } = matter(fs.readFileSync(file, "utf8"));
  const headings = [...content.matchAll(/^#{2,3}\s+(.+)$/gm)].map((m) => m[1].replace(/`/g, ""));
  const text = content.replace(/```[\s\S]*?```/g, " ").replace(/<[^>]+>/g, " ").replace(/[#*_`>|\[\]()-]/g, " ").replace(/\s+/g, " ").trim();
  entries.push({ slug, title: data.title ?? slug, description: data.description ?? "", section: s.title, headings, text: text.slice(0, 4000) });
}
fs.mkdirSync(path.join(process.cwd(), "public"), { recursive: true });
fs.writeFileSync(path.join(process.cwd(), "public/search-index.json"), JSON.stringify(entries));
console.log(`search index: ${entries.length} pages`);
