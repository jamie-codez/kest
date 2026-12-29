import { SITE } from "@/lib/site";

const badges = [
  {
    href: `${SITE.repository}/releases/latest`,
    src: "https://img.shields.io/github/v/release/jamie-codez/kest?label=release",
    // The values are fetched by shields.io and GitHub when the page is viewed, so the alt text says where each badge
    // leads rather than a value that could go stale.
    alt: "Latest stable release, opens the releases page",
  },
  {
    href: `${SITE.repository}/actions/workflows/ci.yml`,
    src: `${SITE.repository}/actions/workflows/ci.yml/badge.svg?branch=main`,
    alt: "CI status on main, opens the CI workflow",
  },
  {
    href: `${SITE.repository}/actions/workflows/release.yml`,
    src: `${SITE.repository}/actions/workflows/release.yml/badge.svg?branch=dev`,
    alt: "Release workflow status on dev, opens the release workflow",
  },
];

/**
 * Version and status badges for the header. They are images from shields.io and GitHub, so they stay current without a
 * rebuild. Shown from the extra-large breakpoint up: at 1024px the nav, search and theme toggle need the room.
 */
export function HeaderBadges() {
  return (
    <div className="ml-2 hidden items-center gap-1.5 xl:flex">
      {badges.map((badge) => (
        <a key={badge.alt} href={badge.href} target="_blank" rel="noopener noreferrer" className="inline-flex">
          {/* eslint-disable-next-line @next/next/no-img-element -- remote badge images; their size is fixed below */}
          <img src={badge.src} alt={badge.alt} height={20} loading="lazy" className="h-5 w-auto" />
        </a>
      ))}
    </div>
  );
}
