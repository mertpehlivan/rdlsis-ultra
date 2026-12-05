import { Link } from "@/i18n/navigation";
import { cn } from "@/lib/utils";

export interface BrandProps {
  name: string;
  tagline: string;
  logoUrl?: string | null;
  shortName?: string | null;
  className?: string;
  /** Drawn on the institution-coloured header bar: text and monogram follow the bar's foreground. */
  onBrand?: boolean;
}

/**
 * Ghost buttons placed directly inside a header bar filled with the institution colour (bg-brand):
 * they take the bar's foreground instead of the page text colour.
 */
export const ON_BRAND_ACTIONS =
  "text-brand-fg [&>a]:text-brand-fg [&>a:hover]:bg-brand-fg/10 [&>a:hover]:text-brand-fg [&>button]:text-brand-fg " +
  "[&>button:hover]:bg-brand-fg/10 [&>button:hover]:text-brand-fg";

/** Logo on the coloured bar: a light tile keeps dark logos readable on dark institution colours. */
export const ON_BRAND_LOGO = "bg-white p-0.5";

/** Institution mark: logo when configured, otherwise a serif monogram on the accent colour. */
export function Brand({ name, tagline, logoUrl, shortName, className, onBrand = false }: BrandProps) {
  const monogram = (shortName || name).trim().slice(0, 2).toLocaleUpperCase();
  return (
    <Link href="/" className={cn("group flex min-w-0 items-center gap-3 rounded-md", className)}>
      {logoUrl ? (
        // Runtime-configured logo served by the API; next/image would require build-time remote patterns.
        // eslint-disable-next-line @next/next/no-img-element
        <img src={logoUrl} alt="" className={cn("size-9 shrink-0 rounded-md object-contain", onBrand && ON_BRAND_LOGO)} />
      ) : (
        <span
          aria-hidden="true"
          className={cn(
            "flex size-9 shrink-0 items-center justify-center rounded-md font-serif text-sm font-semibold",
            onBrand ? "bg-brand-fg/15 text-brand-fg" : "bg-accent text-accent-fg",
          )}
        >
          {monogram}
        </span>
      )}
      <span className="flex min-w-0 flex-col">
        <span
          className={cn(
            "truncate font-serif text-base leading-tight font-semibold",
            onBrand ? "text-brand-fg group-hover:underline" : "group-hover:text-accent",
          )}
        >
          {name}
        </span>
        <span className={cn("truncate text-xs", onBrand ? "text-brand-fg/75" : "text-muted")}>{tagline}</span>
      </span>
    </Link>
  );
}
