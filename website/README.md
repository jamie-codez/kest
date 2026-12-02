# Kest documentation site

Live at **https://kest.rokenite.com**, deployed to Cloudflare Workers from the `prod` branch.

The documentation for Kest: the guides, the reference for every package, the gap analysis and the release notes. It is a Next.js 16 app with MDX pages, Tailwind CSS and shadcn-style components, with in-browser search and Mermaid diagrams.

It documents the framework. It is not the API reference that a Kest application serves for its own endpoints; that is `packages/api-docs/ui`, a separate app that is bundled into the framework.

## Run it

Requires Node 24 (the version CI uses) and pnpm, whose version is pinned in `package.json`.

```bash
pnpm install
pnpm dev        # http://localhost:3000, with search rebuilt first
pnpm build      # production build, search index rebuilt first
pnpm start      # serves the production build
pnpm lint
```

`predev` and `prebuild` run `scripts/search-index.mjs`, which writes `public/search-index.json` from the pages and the sidebar. Run it by hand after changing content if you only need the index.

## What is where

| Path | What it holds |
|---|---|
| `content/**/*.mdx` | 200 pages. The URL of a page is its path, so `content/data/orm.mdx` is `/docs/data/orm`. |
| `src/lib/nav.ts` | The sidebar. **Generated**: edit `tools/nav_table.py` instead. |
| `src/app/docs/` | The routes that render a page, its table of contents and its previous and next links. |
| `src/components/mdx.tsx` | The components a page can use: `Callout` (`note`, `tip`, `warning`), `Cards` with `Card`, and `Mermaid`. Code blocks are highlighted and get a copy button. |
| `src/components/search-dialog.tsx` | Search, reading `public/search-index.json`. |
| `public/` | Static files, including the generated search index. |

Every page starts with a frontmatter block that sets the title and the description, which are also the search result text:

```mdx
---
title: "Migrations"
description: "Generating migrations by comparing your entities with the database."
---

Text, with `##` and `###` headings for the table of contents.
```

## Where pages come from

The pages are not all written by hand. There are three kinds, and each has its own rule.

- **Generated (about 150 pages).** Their source is in `tools/pages/*.py`, and each file calls `page(slug, title, description, body)`. The generated file carries the marker `{/* gen-pages */}`. **Edit the Python source, not the MDX**, because the next run overwrites the page.
- **Stubs (14 pages).** Sidebar entries that have no page yet. They say so, and the text is in `tools/stubs.json`. The generator replaces a stub with a real page as soon as one exists.
- **Hand-written (about 36 pages).** Pages without a marker. The generator never overwrites them, so write these directly in `content/`.

To regenerate everything from the repository root:

```bash
bash tools/gen-pages.sh
```

That runs every `tools/pages/p*.py` file, then `tools/gen-sidebar.py` (which writes `src/lib/nav.ts`), then `tools/check-links.py`. The link check reports broken internal links and pages that are not in the sidebar. It should report **0 problems**. Pages outside the sidebar are listed by name; the sidebar is edited in `tools/nav_table.py`.

## Adding a page

1. Write the page in `tools/pages/` with `page(...)`, or in `content/` if it is a one-off that the generator should not touch.
2. Add its slug to the right section in `tools/nav_table.py` so it appears in the sidebar.
3. Run `bash tools/gen-pages.sh` and fix anything the link check reports.
4. Run `pnpm dev` and check the page, its table of contents and its previous and next links.

Link to other pages with absolute paths such as `/docs/data/orm`, and to a heading with `/docs/data/orm#transactions`.

## Writing

- Lead with what the reader can do, then the reason. Put one working example before the explanation.
- Use `<Callout type="warning">` for limits and `<Callout type="note">` for asides. A page that claims a feature is tested should say where the test is, in a `Tested` callout.
- Code blocks take a language name (`kotlin`, `bash`, `sql`). When the same task has a Kotlin and a Java version, give each its own heading.
- Describe a gap plainly in the page that owns the feature, and list it in `content/reference/gaps.mdx`, which is the single list of what is not built yet.

## Next.js notes

This is Next.js 16, which has changes from earlier versions. Read the relevant guide in `node_modules/next/dist/docs/` before you change routing or configuration. `AGENTS.md` has the detail.

## Search engines

- `src/lib/site.ts` holds the site's name, address and description. `layout.tsx` turns them into the default title, Open Graph and Twitter tags, robots settings, and JSON-LD structured data (a `WebSite` and a `SoftwareApplication`).
- Each docs page gets its title and description from its frontmatter, plus a canonical URL. Pages still marked `todo` or `na` in `tools/nav_table.py` are `noindex` and left out of the sitemap.
- `src/app/sitemap.ts` writes `/sitemap.xml` and `src/app/robots.ts` writes `/robots.txt` at build time.
- To verify the site with Google Search Console, set `NEXT_PUBLIC_GOOGLE_SITE_VERIFICATION` to the token it gives you when the build runs. Then submit `https://kest.rokenite.com/sitemap.xml`.
