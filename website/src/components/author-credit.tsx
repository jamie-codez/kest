import Image from "next/image";
import { cn } from "cn";
import { Badge } from "@/components/ui/badge";
import { SITE } from "@/lib/site";

/**
 * Who made Kest. The header gets a compact "by @handle" pill; the footer gets the full credit with the role and the website.
 * The avatar is the GitHub profile picture, so the credit stays correct when the picture changes.
 */
export function AuthorCredit({ variant = "footer", className }: { variant?: "header" | "footer"; className?: string }) {
  const { author } = SITE;
  const avatar = `https://github.com/${author.handle}.png?size=64`;
  const website = new URL(author.website).hostname.replace(/^www\./, "");

  if (variant === "header") {
    return (
      <a
        href={author.github}
        target="_blank"
        rel="noopener noreferrer"
        aria-label={`Created by ${author.handle} on GitHub`}
        className={cn(
          "hidden items-center gap-2 rounded-full border py-1 pl-1 pr-3 text-xs text-muted-foreground transition-colors hover:text-foreground sm:inline-flex",
          className,
        )}
      >
        <Image src={avatar} alt="" width={20} height={20} unoptimized className="size-5 rounded-full" />
        <span>
          by <span className="font-medium text-foreground">@{author.handle}</span>
        </span>
      </a>
    );
  }

  return (
    <div className={cn("flex flex-col items-center gap-3 text-sm text-muted-foreground", className)}>
      <div className="flex flex-wrap items-center justify-center gap-x-3 gap-y-2">
        <span>Created and maintained by</span>
        <a
          href={author.github}
          target="_blank"
          rel="noopener noreferrer"
          className="inline-flex items-center gap-2 font-medium text-foreground underline-offset-4 hover:underline"
        >
          <Image src={avatar} alt="" width={28} height={28} unoptimized className="size-7 rounded-full ring-2 ring-border" />
          @{author.handle}
        </a>
        <Badge variant="secondary">{author.role}</Badge>
      </div>
      <a
        href={author.website}
        target="_blank"
        rel="noopener noreferrer"
        className="text-xs underline-offset-4 transition-colors hover:text-foreground hover:underline"
      >
        {website} ↗
      </a>
    </div>
  );
}
