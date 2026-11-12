import Link from "next/link";

/** The mark: a K drawn as a graph (stem, two branches, three nodes), the shape of the module graph Kest checks while it compiles. */
export function LogoMark({ className = "size-7" }: { className?: string }) {
  return (
    <svg viewBox="0 0 64 64" className={className} aria-hidden="true">
      <defs>
        <linearGradient id="kest-g" x1="8" y1="4" x2="58" y2="60" gradientUnits="userSpaceOnUse">
          <stop offset="0" stopColor="#7c83ff" />
          <stop offset="1" stopColor="#4338ca" />
        </linearGradient>
      </defs>
      <rect width="64" height="64" rx="16" fill="url(#kest-g)" />
      <path d="M21 14v36" stroke="#fff" strokeWidth="6" strokeLinecap="round" />
      <path d="M43 15 24 33l19 18" stroke="#fff" strokeWidth="6" strokeLinecap="round" strokeLinejoin="round" fill="none" />
      <circle cx="45" cy="14" r="4.5" fill="#fde68a" />
      <circle cx="45" cy="52" r="4.5" fill="#a7f3d0" />
      <circle cx="21" cy="33" r="4.5" fill="#fff" stroke="#4f46e5" strokeWidth="2" />
    </svg>
  );
}

export function Logo() {
  return (
    <Link href="/" className="flex items-center gap-2.5 font-semibold tracking-tight">
      <LogoMark />
      <span className="text-[1.05rem]">Kest</span>
    </Link>
  );
}
