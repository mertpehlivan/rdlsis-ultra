import { ExternalLink, Globe2, LockOpen, Mail } from "lucide-react";
import { getFormatter, getTranslations } from "next-intl/server";
import { Link } from "@/i18n/navigation";
import { localizedWithLang, languageName } from "@/lib/public/text";
import type { WorkRow } from "@/lib/public/types";
import { safeHttpUrl } from "@/lib/safe-url";
import { sourceShortName } from "@/lib/sources";

const MAX_AUTHORS = 10;
const MAX_KEYWORDS = 8;
/** Identifier schemes worth a chip on the card (the work page lists them all). */
const CARD_IDS = ["wos", "scopus", "pmid", "arxiv"];

/**
 * A publication on the public profile, as full as the rdl-sis card: type, open access, indexes and quartile badges;
 * linked authors (corresponding marked); the bibliographic reference; citations per source; DOI, FWCI, citation
 * percentile, international co-authorship, language and link; keywords and SDGs; the abstract on request.
 * Falls back to the short list item when the list was read without details.
 */
export async function WorkCard({
  work,
  locale,
}: {
  work: WorkRow;
  locale: string;
}) {
  const [t, tc, format] = await Promise.all([
    getTranslations("portal"),
    getTranslations("portal.card"),
    getFormatter(),
  ]);
  const d = work.detail;
  const href = `/publications/${work.publicId}-${work.slug}`;
  const contributors =
    d?.contributors ??
    work.authors.map((name) => ({
      name,
      corresponding: null,
      researcherSlug: null,
    }));
  const shown = contributors.slice(0, MAX_AUTHORS);
  const more = contributors.length - shown.length;
  const abstract = d ? localizedWithLang(d.abstract, locale) : null;
  const url = safeHttpUrl(d?.url);
  const reference = [
    d?.volume
      ? `${t("volume", { value: d.volume })}${d.issue ? ` (${d.issue})` : ""}`
      : d?.issue
        ? t("issue", { value: d.issue })
        : null,
    d?.pages ? t("pages", { value: d.pages }) : null,
  ].filter(Boolean);
  const ids = (d?.identifiers ?? []).filter((i) => CARD_IDS.includes(i.scheme));
  const pct =
    d?.citationPercentile != null
      ? Math.max(1, Math.round((1 - d.citationPercentile) * 100))
      : null;
  const chip =
    "inline-flex items-center gap-1 rounded-md border px-1.5 py-0.5 text-[0.6875rem] font-semibold";

  return (
    <article className="flex flex-col gap-3 py-5 first:pt-0 last:pb-0">
      {/* badges: type, open access, indexes, quartiles */}
      <div className="flex flex-wrap items-center gap-1.5">
        {work.type ? (
          <span
            className={`${chip} border-accent/30 bg-accent-soft text-accent`}
          >
            {work.type}
          </span>
        ) : null}
        {d?.open ? (
          <span
            className={`${chip} border-emerald-500/30 bg-emerald-500/10 text-emerald-700 dark:text-emerald-400`}
          >
            <LockOpen className="size-3" aria-hidden="true" />
            {d.openAccessLabel ?? t("openAccess")}
          </span>
        ) : null}
        {d?.indexes.map((i) => (
          <span
            key={i.code}
            className={`${chip} border-border bg-surface-2 text-fg/80`}
          >
            {i.label ?? i.code}
          </span>
        ))}
        {d?.quartiles.map((q) => (
          <span
            key={q.source}
            className={`${chip} border-amber-500/30 bg-amber-500/10 text-amber-700 dark:text-amber-400`}
            title={q.metricYear ? String(q.metricYear) : undefined}
          >
            {`${sourceShortName(q.source)} ${q.quartile}`}
          </span>
        ))}
      </div>

      <div className="flex flex-col gap-4 sm:flex-row sm:items-start">
        <div className="flex min-w-0 flex-1 flex-col gap-2">
          <h3 className="font-serif text-lg leading-snug font-semibold">
            <Link
              href={href}
              className="hover:text-accent hover:underline hover:underline-offset-4"
            >
              {work.title ?? t("untitled")}
            </Link>
          </h3>
          {shown.length > 0 ? (
            <p className="text-sm text-fg/90">
              {shown.map((a, i) => (
                <span key={`${a.name}-${i}`}>
                  {i > 0 ? "; " : null}
                  {a.researcherSlug ? (
                    <Link
                      href={`/researchers/${a.researcherSlug}`}
                      className="font-medium text-accent hover:underline"
                    >
                      {a.name}
                    </Link>
                  ) : (
                    a.name
                  )}
                  {a.corresponding ? (
                    <Mail
                      className="ms-0.5 inline size-3 align-baseline text-muted"
                      aria-label={tc("corresponding")}
                    />
                  ) : null}
                </span>
              ))}
              {more > 0 ? (
                <span className="text-muted">{` ${t("andMore", { count: more })}`}</span>
              ) : null}
            </p>
          ) : null}
          <p className="flex flex-wrap items-center gap-x-2 gap-y-1 text-sm text-muted">
            {work.venue ? (
              <span className="text-fg/80 italic">{work.venue}</span>
            ) : null}
            {reference.length > 0 ? <span>{reference.join(", ")}</span> : null}
            {work.year ? (
              <span className="tabular-nums">{work.year}</span>
            ) : null}
          </p>
        </div>

        {d && d.citations.length > 0 ? (
          <dl
            aria-label={tc("citationsBySource")}
            className="grid shrink-0 grid-cols-[auto_auto] gap-x-3 gap-y-0.5 rounded-lg border border-border bg-surface-2/60 px-3 py-2 text-xs sm:min-w-32"
          >
            {d.citations.map((c) => (
              <div key={c.source} className="contents">
                <dt className="text-muted">{sourceShortName(c.source)}</dt>
                <dd className="text-end font-bold text-fg tabular-nums">
                  {format.number(c.citations)}
                </dd>
              </div>
            ))}
          </dl>
        ) : null}
      </div>

      {/* identifiers and indicators */}
      <div className="flex flex-wrap items-center gap-x-3 gap-y-1.5 text-xs text-muted">
        {work.doi ? (
          <a
            href={`https://doi.org/${work.doi}`}
            className="font-mono text-accent hover:underline"
            rel="noopener noreferrer"
          >
            {`doi:${work.doi}`}
          </a>
        ) : null}
        {ids.map((i) => (
          <span key={i.scheme} className="font-mono">
            {`${i.scheme === "wos" ? "WoS" : i.scheme === "scopus" ? "Scopus" : i.scheme.toUpperCase()}: ${i.value}`}
          </span>
        ))}
        {d?.fwci != null ? (
          <span className={`${chip} border-border text-fg/80`}>
            {tc("fwci", {
              value: format.number(d.fwci, { maximumFractionDigits: 2 }),
            })}
          </span>
        ) : null}
        {pct != null && pct <= 50 ? (
          <span className={`${chip} border-border text-fg/80`}>
            {tc("topPercent", { value: pct })}
          </span>
        ) : null}
        {d?.international ? (
          <span className={`${chip} border-border text-fg/80`}>
            <Globe2 className="size-3" aria-hidden="true" />
            {tc("international")}
          </span>
        ) : null}
        {d?.authorCount ? (
          <span>{tc("authorCount", { count: d.authorCount })}</span>
        ) : null}
        {d?.language ? <span>{languageName(d.language, locale)}</span> : null}
        {url ? (
          <a
            href={url}
            className="inline-flex items-center gap-1 text-accent hover:underline"
            rel="noopener noreferrer"
            target="_blank"
          >
            <ExternalLink className="size-3" aria-hidden="true" />
            {t("openLink")}
            <span className="sr-only">{t("opensExternal")}</span>
          </a>
        ) : null}
      </div>

      {d && (d.keywords.length > 0 || d.sdgs.length > 0) ? (
        <ul className="flex flex-wrap gap-1.5">
          {d.keywords.slice(0, MAX_KEYWORDS).map((k) => (
            <li
              key={k}
              className="rounded-md bg-surface-2 px-2 py-0.5 text-[0.6875rem] text-fg/80"
            >
              {k}
            </li>
          ))}
          {d.sdgs.map((n) => (
            <li
              key={`sdg-${n}`}
              className="rounded-md bg-sky-500/10 px-2 py-0.5 text-[0.6875rem] font-semibold text-sky-700 dark:text-sky-400"
            >
              {tc("sdg", { n })}
            </li>
          ))}
        </ul>
      ) : null}

      {abstract ? (
        <details className="group text-sm">
          <summary className="w-fit cursor-pointer text-xs font-semibold text-accent hover:underline">
            {tc("showAbstract")}
          </summary>
          <p lang={abstract.lang} className="mt-2 leading-6 text-fg/90">
            {abstract.text}
          </p>
        </details>
      ) : null}
    </article>
  );
}

/** Publication cards with dividers. */
export async function WorkCardList({
  works,
  locale,
}: {
  works: WorkRow[];
  locale: string;
}) {
  return (
    <ol className="flex flex-col divide-y divide-border">
      {works.map((w) => (
        <li key={w.publicId}>
          <WorkCard work={w} locale={locale} />
        </li>
      ))}
    </ol>
  );
}
