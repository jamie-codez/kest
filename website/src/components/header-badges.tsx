import { SITE } from "@/lib/site";

const badges = [
  {
    href: `${SITE.repository}/releases/latest`,
    src: "https://img.shields.io/github/v/release/jamie-codez/kest?label=release",
    alt: "Latest stable release",
  },
  {
    href: `${SITE.repository}/actions/workflows/ci.yml`,
    src: `${SITE.repository}/actions/workflows/ci.yml/badge.svg?branch=main`,
    alt: "CI status on main",
  },
  {
    href: `${SITE.repository}/actions/workflows/release.yml`,
    src: `${SITE.repository}/actions/workflows/release.yml/badge.svg?branch=dev`,
    alt: "Release workflow status on dev",
  },
];

/**
 * Version and status badges for the header. They are images from shields.io and GitHub, so they stay current without a
 * rebuild. Shown from the large breakpoint up: the header has no room for them on smaller screens.
 */
export function HeaderBadges() {
  return (
    <div className="ml-2 hidden items-center gap-1.5 lg:flex">
      {badges.map((badge) => (
        <a key={badge.alt} href={badge.href} target="_blank" rel="noopener noreferrer" className="inline-flex">
          {/* eslint-disable-next-line @next/next/no-img-element -- remote badge images; their size is fixed below */}
          <img src={badge.src} alt={badge.alt} height={20} loading="lazy" className="h-5 w-auto" />
        </a>
      ))}
    </div>
  );
}
