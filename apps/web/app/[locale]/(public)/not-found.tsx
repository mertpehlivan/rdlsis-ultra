import { Compass } from "lucide-react";
import { getLocale, getTranslations } from "next-intl/server";
import { SearchBox } from "@/components/public/search-box";
import { Button } from "@/components/ui/button";
import { Link } from "@/i18n/navigation";

/** Localised 404 inside the portal chrome, with a search box to recover. */
export default async function PublicNotFound() {
  const t = await getTranslations("pages");
  const tp = await getTranslations("portal");
  const locale = await getLocale();
  return (
    <div className="mx-auto flex max-w-xl flex-col items-center gap-5 px-4 py-20 text-center sm:py-28">
      <span className="flex size-14 items-center justify-center rounded-full border border-border bg-surface-2 text-muted">
        <Compass className="size-6" aria-hidden="true" />
      </span>
      <h1 className="font-serif text-3xl font-semibold">{t("notFoundTitle")}</h1>
      <p className="text-muted">{t("notFoundBody")}</p>
      <SearchBox locale={locale} id="not-found-search" label={tp("notFoundSearch")} hideLabel={false} className="text-start" />
      <Button asChild variant="secondary">
        <Link href="/">{t("backHome")}</Link>
      </Button>
    </div>
  );
}
