#!/usr/bin/env bash
# Rebuilds every generated docs page, then the sidebar. Run from the repository root.
set -euo pipefail
cd "$(dirname "$0")"
for f in pages/p*.py; do PYTHONPATH=. python3 "$f"; done
cd ..
python3 tools/gen-sidebar.py
python3 tools/check-links.py
