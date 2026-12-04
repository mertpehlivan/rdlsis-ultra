import { Search } from "lucide-react";
import { getTranslations } from "next-intl/server";
import { fieldBase } from "@/components/ui/input";
import { cn } from "@/lib/utils";

export interface SearchBoxProps {
  locale: string;
  defaultValue?: string;
  size?: "md" | "lg";
  /** Visible label text; hidden visually when `hideLabel`. */
  label?: string;
  hideLabel?: boolean;
  className?: string;
  id?: string;
}

/** Global search: a plain GET form to /{locale}/search (no client JavaScript). */
export async function SearchBox({ locale, defaultValue, size = "md", label, hideLabel = true, className, id = "site-search" }: SearchBoxProps) {
  const t = await getTranslations("portal");
  const big = size === "lg";
  return (
    <form role="search" action={`/${locale}/search`} method="get" className={cn("flex w-full flex-col gap-1.5", className)}>
      <label htmlFor={id} className={cn("text-sm font-medium", hideLabel && "sr-only")}>
        {label ?? t("searchLabel")}
      </label>
      <div className="flex w-full gap-2">
        <div className="relative flex-1">
          <Search className={cn("pointer-events-none absolute start-3 top-1/2 -translate-y-1/2 text-muted", big ? "size-5" : "size-4")} aria-hidden="true" />
          <input
            id={id}
            name="q"
            type="search"
            defaultValue={defaultValue}
            placeholder={t("searchPlaceholder")}
            minLength={2}
            maxLength={200}
            autoComplete="off"
            className={cn(fieldBase, big ? "h-12 ps-11 pe-3 text-base" : "h-10 ps-9 pe-3")}
          />
        </div>
        <button
          type="submit"
          className={cn(
            "inline-flex shrink-0 items-center justify-center rounded-md bg-accent font-medium text-accent-fg shadow-card hover:bg-accent/90",
            big ? "h-12 px-6 text-base" : "h-10 px-4 text-sm",
          )}
        >
          {t("searchSubmit")}
        </button>
      </div>
    </form>
  );
}
