"use client";
import { useSyncExternalStore } from "react";

/** Routes live in the hash, so the site works from any path the server mounts it at, and from a single file. */
export type Route =
  | { kind: "home" }
  | { kind: "guide"; index: number }
  | { kind: "tag"; name: string }
  | { kind: "op"; id: string }
  | { kind: "model"; name: string }
  | { kind: "missing" };

export function parseRoute(hash: string): Route {
  const m = /^#\/([^/]*)\/?(.*)$/.exec(hash || "");
  if (!m) return { kind: "home" };
  let arg = m[2] ?? "";
  try {
    arg = decodeURIComponent(arg);
  } catch {
    return { kind: "missing" };
  }
  switch (m[1]) {
    case "":
      return { kind: "home" };
    case "page":
      return /^\d+$/.test(arg) ? { kind: "guide", index: Number(arg) } : { kind: "missing" };
    case "tag":
      return { kind: "tag", name: arg };
    case "op":
      return { kind: "op", id: arg };
    case "model":
      return { kind: "model", name: arg };
    default:
      return { kind: "missing" };
  }
}

export function hrefOf(r: Route): string {
  switch (r.kind) {
    case "home":
      return "#/";
    case "guide":
      return `#/page/${r.index}`;
    case "tag":
      return `#/tag/${encodeURIComponent(r.name)}`;
    case "op":
      return `#/op/${r.id}`;
    case "model":
      return `#/model/${encodeURIComponent(r.name)}`;
    default:
      return "#/";
  }
}

function subscribe(cb: () => void) {
  window.addEventListener("hashchange", cb);
  return () => window.removeEventListener("hashchange", cb);
}

export function useRoute(): Route {
  const hash = useSyncExternalStore(subscribe, () => window.location.hash, () => "");
  return parseRoute(hash);
}
