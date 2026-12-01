#!/usr/bin/env bash
# Builds the API reference site and copies it into the api-docs jar's resources, then writes the file manifest
# the Kotlin side serves from. Run it after changing anything under ui/, and commit the regenerated resources.
set -euo pipefail
cd "$(dirname "$0")"

pnpm install --frozen-lockfile
pnpm build

# The site is one page that navigates with hash links, so the per-route payloads and the 404 page are not shipped.
rm -rf out/_not-found out/404.html out/_not-found.html out/_not-found.txt out/index.txt out/__next.*.txt

DEST=../src/main/resources/io/kest/apidocs/ui
rm -rf "$DEST"
mkdir -p "$DEST"
cp -R out/. "$DEST/"
(cd "$DEST" && find . -type f ! -name files.txt | sed 's|^\./||' | sort > files.txt)
echo "Bundled $(wc -l < "$DEST/files.txt" | tr -d ' ') files into $DEST"
