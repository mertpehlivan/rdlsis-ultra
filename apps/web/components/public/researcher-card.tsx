import { getTranslations } from "next-intl/server";
import { Link } from "@/i18n/navigation";
import type { ResearcherRow } from "@/lib/public/types";
import { initials } from "@/lib/public/text";

/** Directory entry: monogram (fixed size, no layout shift), title + name, primary unit, work count. */
export async function ResearcherCard({ researcher, headingLevel = 3 }: { researcher: ResearcherRow; headingLevel?: 2 | 3 }) {
  const t = await getTranslations("portal");
  const Heading = `h${headingLevel}` as "h3";
  return (
    <article className="relative flex h-full gap-4 rounded-lg border border-border bg-surface p-4 shadow-card transition-colors focus-within:border-accent hover:border-border-strong">
      <span
        aria-hidden="true"
        className="flex size-12 shrink-0 items-center justify-center rounded-full bg-accent-soft font-serif text-base font-semibold text-accent"
      >
        {initials(researcher.displayName)}
      </span>
      <div className="flex min-w-0 flex-col gap-1">
        <Heading className="font-serif text-base leading-snug font-semibold">
          <Link href={`/researchers/${researcher.slug}`} className="after:absolute after:inset-0 hover:text-accent">
            {researcher.academicTitle ? <span className="font-sans text-sm font-normal text-muted">{researcher.academicTitle} </span> : null}
            {researcher.displayName}
          </Link>
        </Heading>
        {researcher.unitName ? <p className="truncate text-sm text-muted">{researcher.unitName}</p> : null}
        <p className="text-xs text-muted">{t("publicationCount", { count: researcher.publications })}</p>
      </div>
    </article>
  );
}
