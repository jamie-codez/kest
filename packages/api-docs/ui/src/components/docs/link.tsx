"use client";
import type { MouseEventHandler, ReactNode } from "react";
import { hrefOf, type Route } from "@/lib/route";

/** An in-site link. Routes are hash links, so the site keeps working at any mount path. */
export function Link({ to, className, children, onClick }: { to: Route; className?: string; children: ReactNode; onClick?: MouseEventHandler<HTMLAnchorElement> }) {
  return (
    <a href={hrefOf(to)} className={className} onClick={onClick}>
      {children}
    </a>
  );
}
