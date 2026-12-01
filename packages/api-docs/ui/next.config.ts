import type { NextConfig } from "next";

// The bundle is copied into the api-docs jar. Its asset URLs start with a placeholder that the
// server replaces with the real mount point (for example /docs/assets), so the site works at any path.
export const ASSET_PLACEHOLDER = "/__KEST_ASSETS__";

const nextConfig: NextConfig = {
  output: "export",
  // Only the production bundle carries the placeholder; "next dev" serves from its own root.
  assetPrefix: process.env.NODE_ENV === "production" ? ASSET_PLACEHOLDER : undefined,
  images: { unoptimized: true },
  reactStrictMode: true,
};

export default nextConfig;
