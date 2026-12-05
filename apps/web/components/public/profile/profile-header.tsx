import {
  ExternalLink,
  FileText,
  Globe,
  MapPin,
  Phone,
  Quote,
  TrendingUp,
  type LucideIcon,
} from "lucide-react";
import { getFormatter, getTranslations } from "next-intl/server";
import { AcademicAvatar } from "@/components/public/academic-avatar";
import { Link } from "@/i18n/navigation";
import { barSources, bestOf, metricValue } from "@/lib/public/profile-metrics";
import type { ResearcherProfile } from "@/lib/public/types";
import { safeHttpUrl } from "@/lib/safe-url";
import { sourceShortName } from "@/lib/sources";
import { BANNER_PATTERN } from "./banner-pattern";

function QuickStat({
  icon: Icon,
  label,
  value,
  hint,
}: {
  icon: LucideIcon;
  label: string;
  value: string;
  hint?: string;
}) {
  return (
    <div className="flex min-w-24 flex-col items-center rounded-lg border border-brand-fg/15 bg-brand-fg/10 px-4 py-2.5 text-center">
      <Icon className="mb-1 size-4 text-brand-fg/70" aria-hidden="true" />
      <span className="font-serif text-xl font-bold tabular-nums">{value}</span>
      <span className="text-[0.625rem] font-semibold tracking-wider text-brand-fg/70 uppercase">
        {label}
      </span>
      {hint ? (
        <span className="text-[0.625rem] text-brand-fg/60">{hint}</span>
      ) : null}
    </div>
  );
}

/**
 * Profile banner in the institution colour (rdl-sis layout): portrait, title, name, units, contact chips and the
 * headline numbers. The highest citation count and h-index are shown with the source that reported them.
 */
export async function ProfileHero({
  profile,
  name,
  publicationCount,
}: {
  profile: ResearcherProfile;
  name: string;
  publicationCount: number;
}) {
  const [t, tp, format] = await Promise.all([
    getTranslations("portal"),
    getTranslations("portal.profile"),
    getFormatter(),
  ]);
  const title = profile.academicTitle;
  const positions = [
    ...new Set(
      profile.affiliations
        .map((a) => a.position)
        .filter((p): p is string => !!p),
    ),
  ].filter((p) => p !== title?.label);
  const citations = bestOf(profile.metrics, "citations_total");
  const hIndex = bestOf(profile.metrics, "h_index");
  const website = safeHttpUrl(profile.contact?.website ?? null);
  const chip =
    "inline-flex items-center gap-1.5 rounded-full border border-brand-fg/15 bg-brand-fg/10 px-3 py-1 text-xs font-medium";

  return (
    <section className="relative overflow-hidden bg-brand text-brand-fg [--accent:var(--brand-fg)]">
      <div
        className="pointer-events-none absolute inset-0 opacity-[0.05]"
        style={{ backgroundImage: BANNER_PATTERN }}
        aria-hidden="true"
      />
      <div className="relative flex flex-col gap-6 px-4 py-8 sm:flex-row sm:items-center sm:px-6 lg:px-8">
        <div className="relative h-32 w-28 shrink-0 overflow-hidden rounded-lg border-2 border-brand-fg/20 bg-brand-fg/10 shadow-overlay">
          {profile.photoUrl ? (
            // Served by the API (runtime URL); next/image would need build-time remote patterns.
            // eslint-disable-next-line @next/next/no-img-element
            <img
              src={profile.photoUrl}
              alt={tp("photoAlt", { name })}
              className="size-full object-cover"
            />
          ) : (
            <AcademicAvatar className="size-full rounded-none bg-transparent text-brand-fg/70" />
          )}
        </div>

        <div className="flex min-w-0 flex-1 flex-col gap-2">
          {title?.label || positions.length > 0 ? (
            <div className="flex flex-wrap items-center gap-2">
              {title?.label ? (
                <span className="rounded-md bg-brand-fg/20 px-2.5 py-0.5 text-xs font-bold">
                  {title.label}
                </span>
              ) : null}
              {positions.map((p) => (
                <span
                  key={p}
                  className="rounded-md border border-brand-fg/25 px-2.5 py-0.5 text-xs font-semibold text-brand-fg/85"
                >
                  {p}
                </span>
              ))}
            </div>
          ) : null}
          <h1 className="font-serif text-2xl leading-tight font-bold sm:text-3xl">
            {title?.abbr ? (
              <abbr
                title={title.label ?? undefined}
                className="me-2 font-normal text-brand-fg/80 no-underline"
              >
                {title.abbr}
              </abbr>
            ) : null}
            {name}
          </h1>
          {profile.affiliations.length > 0 ? (
            <ul
              className="flex flex-wrap gap-x-2 text-sm text-brand-fg/80"
              aria-label={t("affiliations")}
            >
              {profile.affiliations.map((a, i) => (
                <li
                  key={`${a.unitSlug}-${i}`}
                  className="flex items-center gap-2"
                >
                  {i > 0 ? <span aria-hidden="true">·</span> : null}
                  <Link
                    href={`/units/${a.unitSlug}`}
                    className="font-medium hover:underline"
                  >
                    {a.unitName ?? a.unitSlug}
                  </Link>
                </li>
              ))}
            </ul>
          ) : null}
          {profile.contact ? (
            <ul className="mt-1 flex flex-wrap gap-2">
              {profile.contact.phone ? (
                <li className={chip}>
                  <Phone className="size-3" aria-hidden="true" />
                  <span className="sr-only">{t("contactPhone")}</span>
                  {profile.contact.phone}
                </li>
              ) : null}
              {profile.contact.office ? (
                <li className={chip}>
                  <MapPin className="size-3" aria-hidden="true" />
                  <span className="sr-only">{t("contactOffice")}</span>
                  {profile.contact.office}
                </li>
              ) : null}
              {website ? (
                <li>
                  <a
                    href={website}
                    rel="me noopener noreferrer"
                    className={`${chip} hover:bg-brand-fg/20`}
                  >
                    <Globe className="size-3" aria-hidden="true" />
                    {t("contactWebsite")}
                    <ExternalLink
                      className="size-3 opacity-70"
                      aria-hidden="true"
                    />
                    <span className="sr-only">{t("opensExternal")}</span>
                  </a>
                </li>
              ) : null}
            </ul>
          ) : null}
        </div>

        <div className="flex gap-2 sm:gap-3">
          <QuickStat
            icon={FileText}
            label={tp("quickPublications")}
            value={format.number(publicationCount)}
          />
          {citations && citations.value > 0 ? (
            <QuickStat
              icon={Quote}
              label={tp("quickCitations")}
              value={format.number(citations.value)}
              hint={sourceShortName(citations.source)}
            />
          ) : null}
          {hIndex && hIndex.value > 0 ? (
            <QuickStat
              icon={TrendingUp}
              label={tp("quickHIndex")}
              value={format.number(hIndex.value)}
              hint={sourceShortName(hIndex.source)}
            />
          ) : null}
        </div>
      </div>
    </section>
  );
}

/** Strip of per-source indicators under the banner; WoS, Scopus and Scholar always appear (— when unknown). */
export async function ProfileMetricsBar({
  profile,
  publicationCount,
}: {
  profile: ResearcherProfile;
  publicationCount: number;
}) {
  const [tp, format] = await Promise.all([
    getTranslations("portal.profile"),
    getFormatter(),
  ]);
  const show = (v: number | null) => (v === null ? "—" : format.number(v));
  const cells: { key: string; label: string; value: string }[] = [
    {
      key: "pubs",
      label: tp("barPublications"),
      value: format.number(publicationCount),
    },
  ];
  for (const s of barSources(profile.metrics)) {
    const source = sourceShortName(s);
    cells.push(
      {
        key: `${s}-w`,
        label: tp("barWorks", { source }),
        value: show(metricValue(profile.metrics, s, "works_count")),
      },
      {
        key: `${s}-c`,
        label: tp("barCitations", { source }),
        value: show(metricValue(profile.metrics, s, "citations_total")),
      },
      {
        key: `${s}-h`,
        label: tp("barHIndex", { source }),
        value: show(metricValue(profile.metrics, s, "h_index")),
      },
    );
  }
  return (
    <div className="border-b border-border bg-surface shadow-card">
      <dl
        aria-label={tp("metricsBar")}
        className="flex divide-x divide-border overflow-x-auto px-0 [scrollbar-width:none] sm:px-6 lg:px-8 [&::-webkit-scrollbar]:hidden"
      >
        {cells.map((c) => (
          <div
            key={c.key}
            className="flex min-w-[5.5rem] flex-1 flex-col-reverse items-center justify-start px-2 py-3 text-center"
          >
            <dt className="mt-1 text-[0.625rem] leading-tight font-semibold tracking-wide text-balance text-muted uppercase">
              {c.label}
            </dt>
            <dd className="font-serif text-lg leading-none font-bold tabular-nums">
              {c.value}
            </dd>
          </div>
        ))}
      </dl>
    </div>
  );
}
