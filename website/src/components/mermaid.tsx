"use client";
import { useEffect, useId, useState } from "react";
import { useTheme } from "next-themes";

export function Mermaid({ chart }: { chart: string }) {
  const id = "m" + useId().replace(/[^a-zA-Z0-9]/g, "");
  const { resolvedTheme } = useTheme();
  const [svg, setSvg] = useState("");
  const [error, setError] = useState("");

  useEffect(() => {
    let cancelled = false;
    (async () => {
      try {
        const mermaid = (await import("mermaid")).default;
        const dark = resolvedTheme === "dark";
        mermaid.initialize({
          startOnLoad: false,
          flowchart: { wrappingWidth: 360, padding: 12 },
          theme: "base",
          fontFamily: "var(--font-jetbrains), ui-monospace, monospace",
          themeVariables: dark
            ? { background: "transparent", primaryColor: "#2b2a4a", primaryBorderColor: "#8b8cf0", primaryTextColor: "#e8e8f5", lineColor: "#8b8cf0", secondaryColor: "#23233a", tertiaryColor: "#1c1c2e", noteBkgColor: "#2b2a4a", noteTextColor: "#e8e8f5", actorBkg: "#2b2a4a", actorBorder: "#8b8cf0", actorTextColor: "#e8e8f5", signalColor: "#c5c6f5", signalTextColor: "#e8e8f5", labelTextColor: "#e8e8f5", clusterBkg: "#1f1f33", clusterBorder: "#44446b", edgeLabelBackground: "#1c1c2e", textColor: "#e8e8f5" }
            : { background: "transparent", primaryColor: "#ececff", primaryBorderColor: "#5b5bd6", primaryTextColor: "#1f1f3d", lineColor: "#5b5bd6", secondaryColor: "#f4f4ff", tertiaryColor: "#ffffff", noteBkgColor: "#f4f4ff", noteTextColor: "#1f1f3d", actorBkg: "#ececff", actorBorder: "#5b5bd6", actorTextColor: "#1f1f3d", signalColor: "#3b3b8f", signalTextColor: "#1f1f3d", clusterBkg: "#f7f7ff", clusterBorder: "#c9c9f0", edgeLabelBackground: "#ffffff", textColor: "#1f1f3d" },
        });
        const out = await mermaid.render(id, chart);
        if (!cancelled) { setSvg(out.svg); setError(""); }
      } catch (e) {
        if (!cancelled) setError(String(e));
      }
    })();
    return () => { cancelled = true; };
  }, [chart, resolvedTheme, id]);

  if (error) return <pre className="mermaid-figure text-xs text-red-500">{error}</pre>;
  return <div className="mermaid-figure" aria-label="diagram" dangerouslySetInnerHTML={{ __html: svg || "<span style='opacity:.5;font-size:.8rem'>Loading diagram…</span>" }} />;
}
