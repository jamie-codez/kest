import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  // Every page is prerendered to HTML at build time, and the site is served as plain files (Cloudflare Workers static assets).
  // Nothing runs on the server, so syntax highlighting and the MDX are done once, during the build.
  output: "export",
  turbopack: {
    rules: {
      "*.css": {
        loaders: ["@tailwindcss/turbopack"],
        as: "*.css",
      },
    },
  },
};

export default nextConfig;
