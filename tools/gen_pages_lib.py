"""Helpers for tools/pages/*.py: every sidebar entry gets a page of its own. Pages are written to website/content/<slug>.mdx with a marker so they can be regenerated."""
import json, os, re
ROOT = os.path.join(os.path.dirname(__file__), "..", "website", "content")
MARK = "{/* gen-pages */}"

def _slug(h):
    h = re.sub(r"[`*]", "", h.lower()); h = re.sub(r"[^\w\- ]", "", h); return h.replace(" ", "-")

def ext(slug, heading, level=2):
    """The body of '## heading' in content/<slug>.mdx up to the next heading of the same level, without the heading line."""
    text = open(os.path.join(ROOT, slug + ".mdx")).read()
    pat = re.compile(r"^" + "#" * level + r" (.+)$", re.M)
    ms = list(pat.finditer(text))
    for i, m in enumerate(ms):
        if _slug(m.group(1)) == _slug(heading) or m.group(1).strip() == heading:
            end = ms[i + 1].start() if i + 1 < len(ms) else len(text)
            return text[m.end():end].strip("\n")
    raise KeyError(f"no heading {heading!r} in {slug}")

# links inside text extracted from the source pages point at the pages they were split into
REWRITE = [("/docs/http/pipeline#controller-advice-one-place-for-error-handling", "/docs/concepts/exception-filters#controller-advice"), ("(#controller-advice-one-place-for-error-handling)", "(#controller-advice)"),
           ("/docs/http/pipeline", "/docs/faq/request-lifecycle"), ("/docs/http/engines", "/docs/http/http-adapters"), ("/docs/messaging/websockets", "/docs/websockets/gateways"),
           ("/docs/platform/graphql", "/docs/graphql/quick-start"), ("/docs/platform/reliability#transactional-outbox-outbox", "/docs/reliability/transactional-outbox"),
           ("/docs/platform/reliability#lazy-loaded-modules", "/docs/fundamentals/lazy-loading-modules"), ("/docs/platform/reliability", "/docs/reliability/resilience"),
           ("/docs/http/security", "/docs/security/authentication"), ("/docs/messaging/events-schedule", "/docs/application/events")]

def page(slug, title, desc, body):
    for a, b in REWRITE: body = body.replace(a, b)
    path = os.path.join(ROOT, slug + ".mdx"); os.makedirs(os.path.dirname(path), exist_ok=True)
    if os.path.exists(path):
        old = open(path).read()
        if MARK not in old and "generated-stub" not in old:
            return False   # hand-written: never overwrite
    open(path, "w").write(f"---\ntitle: {json.dumps(title)}\ndescription: {json.dumps(desc)}\n---\n{MARK}\n\n{body.strip()}\n")
    return True

def more(*links):
    return "\n\n## Read more\n\n" + "\n".join(f"- [{t}](/docs/{u})" for t, u in links)

def head(slug):
    """The text of a page before its first '## ' heading."""
    text = open(os.path.join(ROOT, slug + ".mdx")).read().split("---", 2)[2]
    return text.split("\n## ", 1)[0].strip()
