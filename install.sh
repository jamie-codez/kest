#!/usr/bin/env bash
# Installs the `kest` command line tool from a GitHub release.
#
#   curl -fsSL https://raw.githubusercontent.com/jamie-codez/kest/main/install.sh | bash
#   curl -fsSL .../install.sh | KEST_VERSION=0.2.0 bash          # a specific version
#   curl -fsSL .../install.sh | KEST_HOME=$HOME/tools/kest bash  # another folder
#
# It needs Java 11 or newer (the tool is a JVM program) and curl and unzip.
set -euo pipefail

REPO="${KEST_REPO:-jamie-codez/kest}"
KEST_HOME="${KEST_HOME:-$HOME/.kest}"
VERSION="${KEST_VERSION:-latest}"

say()  { printf '%s\n' "$*"; }
fail() { printf 'kest install: %s\n' "$*" >&2; exit 1; }
need() { command -v "$1" >/dev/null 2>&1 || fail "'$1' is required but was not found"; }

need curl; need unzip

# Java 11+ is required at run time.
if command -v java >/dev/null 2>&1; then
  major="$(java -version 2>&1 | sed -n '1s/.*version "\([0-9]*\).*/\1/p')"
  [ "${major:-0}" -ge 11 ] 2>/dev/null || fail "Java 11 or newer is required (found Java ${major:-unknown}). Install a JDK 11 or newer and try again."
else
  fail "Java 11 or newer is required but 'java' was not found on PATH."
fi

api="https://api.github.com/repos/$REPO/releases"
if [ "$VERSION" = "latest" ]; then url="$api/latest"; else url="$api/tags/v${VERSION#v}"; fi

say "Looking up the Kest release ($VERSION) in $REPO ..."
auth=()
[ -n "${GITHUB_TOKEN:-}" ] && auth=(-H "Authorization: Bearer $GITHUB_TOKEN")
json="$(curl -fsSL "${auth[@]}" -H "Accept: application/vnd.github+json" "$url")" || fail "could not read $url (does the release exist, and is the repository public?)"
# The release's assets are fetched through the API URL, which works for public repositories and (with a token) private ones.
asset="$(printf '%s\n' "$json" | awk '
  /"url": *"https:\/\/api.github.com\/repos\/[^"]*\/releases\/assets\/[0-9]+"/ { u=$0; sub(/.*"url": *"/,"",u); sub(/".*/,"",u) }
  /"name": *"kest-[^"]*\.zip"/ && !/SNAPSHOT/ { print u; exit }')"
[ -n "$asset" ] || fail "no kest-<version>.zip asset found in that release"

tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
say "Downloading $asset"
curl -fsSL "${auth[@]}" -H "Accept: application/octet-stream" -L "$asset" -o "$tmp/kest.zip"
unzip -q "$tmp/kest.zip" -d "$tmp"
src="$(find "$tmp" -maxdepth 1 -type d -name 'kest-*' | head -1)"
[ -n "$src" ] || fail "unexpected archive layout"

rm -rf "$KEST_HOME"; mkdir -p "$KEST_HOME"
cp -R "$src"/. "$KEST_HOME"/
chmod +x "$KEST_HOME/bin/kest"

say ""
say "Installed Kest CLI to $KEST_HOME"
"$KEST_HOME/bin/kest" version || true
say ""
case ":$PATH:" in
  *":$KEST_HOME/bin:"*) ;;
  *) say "Add it to your PATH:"
     say "    export PATH=\"$KEST_HOME/bin:\$PATH\""
     say "(put that line in ~/.zshrc or ~/.bashrc to keep it)";;
esac
