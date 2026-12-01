# API reference site (ui/)

The page that `useDocs { }` serves at `/docs`. It is a Next.js static export with shadcn/ui components, Tailwind 4 and
`@base-ui/react` primitives. The site is one page that navigates with hash links, so it works at any
mount path.

## How it ships

1. `./build.sh` installs, runs `next build`, and copies `out/` into `packages/api-docs/src/main/resources/io/kest/apidocs/ui/`.
   It also writes `files.txt`, the manifest the server uses to mount every bundled file.
2. The committed resources are what the jar contains. Re-run `build.sh` after any change here and commit the result.
3. At runtime `Docs.kt` replaces the `/__KEST_ASSETS__` placeholder with the real mount point, writes the title, the
   theme (`ThemeConfig`, as CSS variables) and the config block (`#kest-config`) into `index.html`.

## Data

The site reads `<base>/spec.json` (the endpoints, models and guides) and sends Try-it requests from the browser.
`pnpm dev` runs the layout only; for real data, use the bundle from a running server.

## Theme

Colours, fonts, radius and the logo are configured in Kotlin (`theme { }` inside `useDocs`). Their names map onto the
CSS variables in `src/app/globals.css`, so a new colour needs both a variable there and a field in `Theme.kt`.
