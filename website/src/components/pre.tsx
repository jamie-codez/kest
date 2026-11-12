"use client";
import { useRef, useState } from "react";
import { Check, Copy } from "lucide-react";

export function Pre(props: React.ComponentProps<"pre">) {
  const ref = useRef<HTMLPreElement>(null);
  const [copied, setCopied] = useState(false);
  return (
    <div className="group relative">
      <pre ref={ref} {...props} />
      <button
        type="button"
        aria-label="Copy code"
        onClick={() => {
          navigator.clipboard.writeText(ref.current?.innerText ?? "").then(() => { setCopied(true); setTimeout(() => setCopied(false), 1500); });
        }}
        className="absolute right-3 top-3 grid size-8 place-items-center rounded-md border bg-background/80 text-muted-foreground opacity-0 backdrop-blur transition hover:text-foreground group-hover:opacity-100 focus:opacity-100"
      >
        {copied ? <Check className="size-4 text-emerald-500" /> : <Copy className="size-4" />}
      </button>
    </div>
  );
}
