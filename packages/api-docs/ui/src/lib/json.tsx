import { Fragment, type ReactNode } from "react";

/** Colours a JSON document with the theme's syntax colours. Plain text stays readable without a parser. */
export function Json({ text }: { text: string }) {
  const pattern = /("(?:\\u[a-fA-F0-9]{4}|\\[^u]|[^\\"])*"(\s*:)?|\b(?:true|false|null)\b|-?\d+(?:\.\d*)?(?:[eE][+-]?\d+)?)/g;
  const out: ReactNode[] = [];
  let last = 0;
  let key = 0;
  for (const m of text.matchAll(pattern)) {
    const start = m.index ?? 0;
    if (start > last) out.push(<Fragment key={key++}>{text.slice(last, start)}</Fragment>);
    const token = m[0];
    let cls = "syn-number";
    if (token.startsWith('"')) cls = m[2] ? "syn-key" : "syn-string";
    else if (token === "true" || token === "false" || token === "null") cls = "syn-keyword";
    out.push(<span key={key++} className={cls}>{token}</span>);
    last = start + token.length;
  }
  if (last < text.length) out.push(<Fragment key={key++}>{text.slice(last)}</Fragment>);
  return <>{out}</>;
}
