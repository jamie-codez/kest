import { ImageResponse } from "next/og";
import { SITE } from "@/lib/site";

// The preview picture that shared links show. It is served as /og.png, so the file has a .png name (hosts send the right image type) and is rendered once at build time.
export const dynamic = "force-static";

export async function GET() {
  return new ImageResponse(
    (
      <div
        style={{
          display: "flex",
          flexDirection: "column",
          justifyContent: "space-between",
          width: "100%",
          height: "100%",
          padding: "72px",
          background: "linear-gradient(135deg, #0b0f1a 0%, #1e2a4a 100%)",
          color: "#f8fafc",
          fontFamily: "sans-serif",
        }}
      >
        <div style={{ display: "flex", fontSize: 40, fontWeight: 600, color: "#a5b4fc" }}>{SITE.name}</div>
        <div style={{ display: "flex", flexDirection: "column", gap: 24 }}>
          <div style={{ display: "flex", fontSize: 68, fontWeight: 700, lineHeight: 1.1 }}>{SITE.title}</div>
          <div style={{ display: "flex", fontSize: 30, color: "#cbd5e1", lineHeight: 1.35 }}>
            Modules, dependency injection and controllers wired at compile time, for Kotlin and Java.
          </div>
        </div>
        <div style={{ display: "flex", fontSize: 26, color: "#94a3b8" }}>{new URL(SITE.url).host}</div>
      </div>
    ),
    { width: 1200, height: 630 },
  );
}
