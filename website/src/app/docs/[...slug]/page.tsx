import { notFound } from "next/navigation";
import type { Metadata } from "next";
import { MDXRemote } from "next-mdx-remote/rsc";
import remarkGfm from "remark-gfm";
import rehypeSlug from "rehype-slug";
import rehypeAutolinkHeadings from "rehype-autolink-headings";
import rehypePrettyCode from "rehype-pretty-code";
import { FLAT } from "@/lib/nav";
import { headingsOf, neighbours, readDoc } from "@/lib/docs";
import { remarkMermaid } from "@/lib/remark-mermaid";
import { mdxComponents } from "@/components/mdx";
import { Toc } from "@/components/toc";
import { DocPager } from "@/components/doc-pager";

export function generateStaticParams() {
  return FLAT.map((p) => ({ slug: p.slug.split("/") }));
}

export async function generateMetadata({ params }: { params: Promise<{ slug: string[] }> }): Promise<Metadata> {
  const { slug } = await params;
  const key = slug.join("/");
  const doc = readDoc(key);
  if (!doc) return {};
  const item = FLAT.find((p) => p.slug === key);
  const path = `/docs/${key}`;
  // A page still on the to-do list is a status page: it stays out of search results.
  const stub = item?.status === "todo" || item?.status === "na";
  return {
    title: doc.title,
    description: doc.description,
    alternates: { canonical: path },
    robots: stub ? { index: false, follow: true } : { index: true, follow: true },
    openGraph: { type: "article", title: doc.title, description: doc.description, url: path, siteName: "Kest" },
    twitter: { card: "summary", title: doc.title, description: doc.description },
  };
}

export default async function DocPage({ params }: { params: Promise<{ slug: string[] }> }) {
  const { slug: parts } = await params;
  const slug = parts.join("/");
  const doc = readDoc(slug);
  if (!doc) notFound();
  const { current } = neighbours(slug);
  return (
    <div className="flex gap-10 xl:gap-14">
      <article className="min-w-0 max-w-3xl flex-1 py-8 lg:px-10 lg:py-10">
        {current && <p className="mb-3 text-sm font-medium text-primary">{current.section}</p>}
        <div className="docs-prose">
          <h1>{doc.title}</h1>
          {doc.description && <p className="!mt-3 text-lg text-muted-foreground">{doc.description}</p>}
          <MDXRemote
            source={doc.content}
            components={mdxComponents}
            options={{
              mdxOptions: {
                remarkPlugins: [remarkGfm, remarkMermaid],
                rehypePlugins: [
                  rehypeSlug,
                  [rehypeAutolinkHeadings, { behavior: "wrap", properties: { className: ["heading-anchor"] } }],
                  [rehypePrettyCode, { theme: { light: "github-light", dark: "github-dark-dimmed" }, keepBackground: false, defaultLang: "plaintext" }],
                ],
              },
            }}
          />
        </div>
        <DocPager slug={slug} />
      </article>
      <aside className="sticky top-14 hidden h-[calc(100vh-3.5rem)] w-56 shrink-0 overflow-y-auto py-10 xl:block">
        <Toc headings={headingsOf(doc.content)} />
      </aside>
    </div>
  );
}
