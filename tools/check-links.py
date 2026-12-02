#!/usr/bin/env python3
"""Fails when a docs link points at a page that does not exist, a heading anchor that does not exist, or a page is missing from the sidebar."""
import os, re, sys
root = os.path.join(os.path.dirname(__file__), "..", "website")
content = os.path.join(root, "content")
pages = {}
for d, _, fs in os.walk(content):
    for f in fs:
        if f.endswith(".mdx"):
            slug = os.path.relpath(os.path.join(d, f), content)[:-4]; pages[slug] = open(os.path.join(d, f)).read()
def slugify(h):
    h = re.sub(r"[`*]", "", h.lower()); h = re.sub(r"[^\w\- ]", "", h); return h.replace(" ", "-")
nav = open(os.path.join(root, "src/lib/nav.ts")).read()
in_nav = set(re.findall(r'slug: "([^"]+)"', nav))
bad = []
for slug, text in pages.items():
    if slug not in in_nav: continue          # source pages that other pages are built from are not published
    heads = {slugify(m) for m in re.findall(r"^#{2,4} (.+)$", text, re.M)}
    for url in re.findall(r"\]\((/docs/[^)\s]+)\)", text):
        target, _, anchor = url[len("/docs/"):].partition("#")
        if target not in pages: bad.append(f"{slug}: link to missing page /docs/{target}")
        elif target not in in_nav: bad.append(f"{slug}: link to /docs/{target}, which is not in the sidebar (it would not be built)")
        elif anchor and anchor not in {slugify(m) for m in re.findall(r"^#{2,4} (.+)$", pages[target], re.M)}: bad.append(f"{slug}: link to missing anchor /docs/{target}#{anchor}")
    for a in re.findall(r"\]\(#([^)\s]+)\)", text):
        if a not in heads: bad.append(f"{slug}: link to missing anchor #{a}")
for slug in sorted(in_nav - set(pages)): bad.append(f"sidebar entry without a page: {slug}")
# A page outside the sidebar is allowed only when a generator in tools/pages reads it (its text is split into other pages).
generator_text = "".join(open(os.path.join(os.path.dirname(__file__), "pages", f)).read() for f in os.listdir(os.path.join(os.path.dirname(__file__), "pages")) if f.endswith(".py"))
orphans = sorted(set(pages) - in_nav)
sources = [o for o in orphans if f'"{o}"' in generator_text]
unexplained = [o for o in orphans if o not in sources]
for o in unexplained: bad.append(f"page not in the sidebar and not read by any generator: {o} (publish it in tools/nav_table.py, or delete it)")
print(f"{len(pages)} pages, {len(in_nav)} sidebar entries, {len(bad)} problems, {len(sources)} unpublished source pages read by generators")
for b in bad[:60]: print("  ", b)
for o in sources: print("   source (not published):", o)
sys.exit(1 if bad else 0)
