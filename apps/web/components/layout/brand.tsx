import { Link } from "@/i18n/navigation";
import { cn } from "@/lib/utils";

export interface BrandProps {
  name: string;
  tagline: string;
  logoUrl?: string | null;
  shortName?: string | null;
  className?: string;
}

/** Institution mark: logo when configured, otherwise a serif monogram on the accent colour. */
export function Brand({ name, tagline, logoUrl, shortName, className }: BrandProps) {
  const monogram = (shortName || name).trim().slice(0, 2).toLocaleUpperCase();
  return (
    <Link href="/" className={cn("group flex min-w-0 items-center gap-3 rounded-md", className)}>
      {logoUrl ? (
        // Runtime-configured logo served by the API; next/image would require build-time remote patterns.
        // eslint-disable-next-line @next/next/no-img-element
        <img src={logoUrl} alt="" className="size-9 shrink-0 rounded-md object-contain" />
      ) : (
        <span
          aria-hidden="true"
          className="flex size-9 shrink-0 items-center justify-center rounded-md bg-accent font-serif text-sm font-semibold text-accent-fg"
        >
          {monogram}
        </span>
      )}
      <span className="flex min-w-0 flex-col">
        <span className="truncate font-serif text-base leading-tight font-semibold group-hover:text-accent">
          {name}
        </span>
        <span className="truncate text-xs text-muted">{tagline}</span>
      </span>
    </Link>
  );
}
