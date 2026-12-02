import { defineCloudflareConfig } from "@opennextjs/cloudflare";

// The defaults are right for this site: no incremental cache and no image optimisation on the Worker.
export default defineCloudflareConfig({});
