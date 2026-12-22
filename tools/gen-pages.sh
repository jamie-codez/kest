#!/usr/bin/env bash
# Rebuilds the sidebar and checks links. Run from the repository root.
# Every docs page is hand-written MDX in website/content, so nothing rewrites a page: gen-sidebar.py creates a
# placeholder only for a sidebar entry with no file yet, and check-links.py reports problems.
# tools/pages/*.py is the old split of the combined pages. It is not run: its pages all exist now, and running it
# would read headings out of pages that have since been edited.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 tools/gen-sidebar.py
python3 tools/check-links.py
