import { ChevronRight } from "lucide-react";
import { getTranslations } from "next-intl/server";
import { Link } from "@/i18n/navigation";

export interface Crumb {
  name: string;
  /** Locale-less path; the last crumb is the current page. */
  path: string;
}

/** Visible breadcrumb trail (WAI-ARIA breadcrumb pattern); pair with breadcrumbJsonLd for search engines. */
export async function Breadcrumbs({ items }: { items: Crumb[] }) {
  const t = await getTranslations("portal");
  return (
    <nav aria-label={t("breadcrumbs")} className="text-sm text-muted">
      <ol className="flex flex-wrap items-center gap-x-1.5 gap-y-1">
        {items.map((item, i) => {
          const last = i === items.length - 1;
          return (
            <li key={`${item.path}-${i}`} className="flex min-w-0 items-center gap-1.5">
              {last ? (
                <span aria-current="page" className="truncate text-fg">
                  {item.name}
                </span>
              ) : (
                <>
                  <Link href={item.path} className="truncate underline-offset-4 hover:text-fg hover:underline">
                    {item.name}
                  </Link>
                  <ChevronRight className="size-3.5 shrink-0" aria-hidden="true" />
                </>
              )}
            </li>
          );
        })}
      </ol>
    </nav>
  );
}
