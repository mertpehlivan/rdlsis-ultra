import {
  Activity,
  Award,
  BarChart3,
  BookOpen,
  BookOpenText,
  Calendar,
  ExternalLink,
  FlaskConical,
  Link2,
  Newspaper,
  TrendingUp,
  UserRound,
  UsersRound,
} from "lucide-react";
import { NextIntlClientProvider } from "next-intl";
import { getFormatter, getMessages, getTranslations } from "next-intl/server";
import { AcademicAvatar } from "@/components/public/academic-avatar";
import { schemeLabel } from "@/components/public/identifiers";
import { WorkCardList } from "./work-card";
import { Callout } from "@/components/ui/callout";
import { EmptyState } from "@/components/ui/empty-state";
import { Link } from "@/i18n/navigation";
import {
  bestOf,
  metricValue,
  sortSources,
  sourcesWithData,
} from "@/lib/public/profile-metrics";
import { localizedWithLang, toDate } from "@/lib/public/text";
import type {
  ResearcherProfile,
  ResearcherStats,
  WorkRow,
} from "@/lib/public/types";
import { safeHttpUrl } from "@/lib/safe-url";
import { sourceName, sourceShortName } from "@/lib/sources";
import { cn } from "@/lib/utils";
import { ProfileCard, StatTile } from "./profile-card";
import { YearColumns } from "./profile-charts";
import { PowerGraph } from "./power-graph";

type PortalMessages = { portal: { profile: Record<string, unknown> } };
import { profileTabHref } from "./profile-nav";

/** Identifier chips coloured like the rdl-sis "academic profiles" box. */
const SCHEME_TONE: Record<string, string> = {
  orcid: "bg-[#a6ce39]/15 text-[#4d6a00] dark:text-[#c5e47a]",
  scopus: "bg-[#e9711c]/12 text-[#a64a00] dark:text-[#f5a56a]",
  researcherid: "bg-[#5e33bf]/10 text-[#4a2a99] dark:text-[#b9a2f0]",
  wos: "bg-[#5e33bf]/10 text-[#4a2a99] dark:text-[#b9a2f0]",
  scholar: "bg-[#4285f4]/12 text-[#1f5fc4] dark:text-[#8fb6f7]",
};

function citationRows(stats: ResearcherStats | null) {
  if (!stats) return { rows: [], sources: [] as string[] };
  const sources = sortSources([
    ...new Set(stats.citationsByYear.flatMap((r) => Object.keys(r.bySource))),
  ]);
  const rows = stats.citationsByYear
    .filter((r) => Object.values(r.bySource).some((v) => v > 0))
    .map((r) => ({
      year: r.year,
      values: Object.fromEntries(sources.map((s) => [s, r.bySource[s] ?? 0])),
    }));
  return { rows, sources };
}

/** Publications or citations per year (citations when any source reported them, as in rdl-sis). */
async function TrendCard({
  profile,
  stats,
  className,
}: {
  profile: ResearcherProfile;
  stats: ResearcherStats | null;
  className?: string;
}) {
  const [tp, format] = await Promise.all([
    getTranslations("portal.profile"),
    getFormatter(),
  ]);
  const cit = citationRows(stats);
  const pubs = stats?.publicationsByYear ?? [];
  const useCitations = cit.rows.length > 0;
  const range = (years: number[]) => ({
    from: Math.min(...years),
    to: Math.max(...years),
  });
  const perSource = sourcesWithData(profile.metrics)
    .map((s) => ({ s, v: metricValue(profile.metrics, s, "citations_total") }))
    .filter((x): x is { s: string; v: number } => x.v !== null);

  return (
    <ProfileCard
      id="trend-title"
      title={useCitations ? tp("citationsByYear") : tp("publicationsByYear")}
      icon={TrendingUp}
      className={className}
    >
      {useCitations ? (
        <YearColumns
          rows={cit.rows}
          series={cit.sources.map((s) => ({
            key: s,
            label: sourceShortName(s),
          }))}
          summary={tp(
            "citationsByYearSummary",
            range(cit.rows.map((r) => r.year)),
          )}
        />
      ) : pubs.length > 0 ? (
        <YearColumns
          rows={pubs.map((p) => ({ year: p.year, values: { n: p.count } }))}
          series={[{ key: "n", label: tp("tabPublications") }]}
          summary={tp(
            "publicationsByYearSummary",
            range(pubs.map((p) => p.year)),
          )}
        />
      ) : (
        <p className="flex h-40 items-center justify-center text-sm text-muted">
          {tp("noCitationData")}
        </p>
      )}
      {perSource.length > 0 ? (
        <dl className="grid grid-cols-2 gap-3 border-t border-border pt-4 sm:grid-cols-4">
          {perSource.map(({ s, v }) => (
            <div
              key={s}
              className="flex flex-col-reverse items-center text-center"
            >
              <dt className="text-xs font-semibold text-muted">
                {sourceName(s)}
              </dt>
              <dd className="font-serif text-lg font-bold text-accent tabular-nums">
                {format.number(v)}
              </dd>
            </div>
          ))}
        </dl>
      ) : null}
    </ProfileCard>
  );
}

/** "Genel bakış": trend, areas and academic profiles, career summary tiles and the latest works. */
export async function OverviewTab({
  profile,
  stats,
  recent,
  path,
  locale,
}: {
  profile: ResearcherProfile;
  stats: ResearcherStats | null;
  recent: { items: WorkRow[]; total: number };
  path: string;
  locale: string;
}) {
  const [t, tp, format] = await Promise.all([
    getTranslations("portal"),
    getTranslations("portal.profile"),
    getFormatter(),
  ]);
  const bio = localizedWithLang(profile.biography, locale);
  const interests = localizedWithLang(profile.researchInterests, locale);
  const areas = (profile.researchAreas ?? [])
    .map((a) => localizedWithLang(a.area, locale))
    .filter((a): a is NonNullable<typeof a> => !!a);
  const ids = profile.identifiers.map((i) => ({
    ...i,
    url: safeHttpUrl(i.url),
  }));
  const s = stats?.summary;

  return (
    <div className="flex flex-col gap-6">
      {stats?.publicationPower?.length ? (
        <ProfileCard
          id="power-title"
          title={tp("powerTitle")}
          icon={TrendingUp}
          action={
            <span className="rounded-md bg-surface-2 px-2 py-1 text-[0.6875rem] text-muted">
              {tp("powerBadge")}
            </span>
          }
        >
          {/* the graph is a client island: ship it only the profile strings it reads */}
          <NextIntlClientProvider messages={{ portal: { profile: ((await getMessages()) as PortalMessages).portal.profile } }}>
            <PowerGraph points={stats.publicationPower} />
          </NextIntlClientProvider>
        </ProfileCard>
      ) : null}
      {bio ? (
        <ProfileCard id="bio-title" title={t("biography")} icon={UserRound}>
          <div lang={bio.lang} className="flex flex-col gap-3 leading-7">
            {bio.text.split(/\n{2,}/).map((para, i) => (
              <p key={i}>{para}</p>
            ))}
          </div>
        </ProfileCard>
      ) : null}

      <div className="grid gap-6 lg:grid-cols-3">
        <TrendCard profile={profile} stats={stats} className="lg:col-span-2" />
        <div className="flex min-w-0 flex-col gap-6">
          {areas.length > 0 || interests ? (
            <ProfileCard
              id="areas-chips-title"
              title={tp("areasTitle")}
              icon={FlaskConical}
            >
              {areas.length > 0 ? (
                <ul className="flex flex-wrap gap-1.5">
                  {areas.map((a, i) => (
                    <li
                      key={i}
                      lang={a.lang}
                      className="rounded-md bg-accent-soft px-2 py-0.5 text-xs font-medium text-accent"
                    >
                      {a.text}
                    </li>
                  ))}
                </ul>
              ) : null}
              {interests ? (
                <p
                  lang={interests.lang}
                  className="text-sm leading-6 text-fg/85"
                >
                  {interests.text}
                </p>
              ) : null}
            </ProfileCard>
          ) : null}
          {ids.length > 0 ? (
            <ProfileCard
              id="ids-title"
              title={tp("academicProfiles")}
              icon={Link2}
            >
              <ul className="flex flex-wrap gap-2">
                {ids.map((i) => {
                  const tone =
                    SCHEME_TONE[i.scheme.toLowerCase()] ??
                    "bg-surface-2 text-fg";
                  const body = (
                    <>
                      {schemeLabel(i.scheme)}
                      {i.url ? (
                        <ExternalLink className="size-3" aria-hidden="true" />
                      ) : null}
                    </>
                  );
                  return (
                    <li key={`${i.scheme}-${i.value}`}>
                      {i.url ? (
                        <a
                          href={i.url}
                          rel="me noopener noreferrer"
                          title={i.value}
                          className={cn(
                            "inline-flex items-center gap-1 rounded-lg px-2.5 py-1 text-xs font-semibold hover:underline",
                            tone,
                          )}
                        >
                          {body}
                          <span className="sr-only">{`${i.value} ${t("opensExternal")}`}</span>
                        </a>
                      ) : (
                        <span
                          title={i.value}
                          className={cn(
                            "inline-flex items-center gap-1 rounded-lg px-2.5 py-1 text-xs font-semibold",
                            tone,
                          )}
                        >
                          {body}
                        </span>
                      )}
                    </li>
                  );
                })}
              </ul>
            </ProfileCard>
          ) : null}
        </div>
      </div>

      {s && s.totalPublications > 0 ? (
        <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
          <StatTile
            icon={Calendar}
            label={tp("firstPublication")}
            value={s.firstYear ?? "—"}
          />
          <StatTile
            icon={TrendingUp}
            label={tp("mostProductiveYear")}
            value={s.mostProductiveYear ?? "—"}
            hint={
              s.mostProductiveCount > 0
                ? tp("worksCount", { count: s.mostProductiveCount })
                : undefined
            }
          />
          <StatTile
            icon={Activity}
            label={tp("activeYears")}
            value={format.number(s.activeYears)}
          />
          <StatTile
            icon={BarChart3}
            label={tp("avgPerYear")}
            value={format.number(s.avgPerYear, {
              maximumFractionDigits: 1,
              minimumFractionDigits: 1,
            })}
          />
        </div>
      ) : null}

      <ProfileCard
        id="recent-title"
        title={t("latestPublications")}
        icon={BookOpen}
        action={
          <span className="text-xs font-semibold text-muted">
            {tp("worksCount", { count: recent.total })}
          </span>
        }
      >
        {recent.items.length === 0 ? (
          <EmptyState icon={BookOpenText} title={t("noPublicationsYet")} />
        ) : (
          <>
            <WorkCardList works={recent.items} locale={locale} />
            {recent.total > recent.items.length ? (
              <Link
                href={profileTabHref(path, "publications")}
                className="rounded-lg border border-border py-2.5 text-center text-sm font-semibold text-accent hover:bg-accent-soft"
              >
                {tp("viewAll", { count: recent.total })} →
              </Link>
            ) : null}
          </>
        )}
      </ProfileCard>
    </div>
  );
}

/** "İstatistikler": headline values, per-platform indicators, impact, output and collaboration (rdl-sis statistics tab). */
export async function StatsTab({
  profile,
  stats,
}: {
  profile: ResearcherProfile;
  stats: ResearcherStats | null;
}) {
  const [tp, format] = await Promise.all([
    getTranslations("portal.profile"),
    getFormatter(),
  ]);
  const pctLocale = (part: number, whole: number) =>
    whole > 0
      ? format.number(part / whole, {
          style: "percent",
          maximumFractionDigits: 0,
        })
      : "—";
  const hIndex = bestOf(profile.metrics, "h_index");
  const citations = bestOf(profile.metrics, "citations_total");
  const sources = sourcesWithData(profile.metrics);
  const s = stats?.summary;

  const impact: { key: string; label: string; value: string; hint: string }[] =
    [];
  if (stats) {
    const { fwci, authorship, openAccess, international } = stats;
    if (fwci.known >= 3 && fwci.mean !== null) {
      impact.push({
        key: "fwci",
        label: tp("fwciMean"),
        value: format.number(fwci.mean, { maximumFractionDigits: 2 }),
        hint: tp("fwciHint", {
          median:
            fwci.median === null
              ? "—"
              : format.number(fwci.median, { maximumFractionDigits: 2 }),
          above: fwci.aboveWorldAverage,
          known: fwci.known,
        }),
      });
    }
    if (authorship.known >= 3) {
      impact.push({
        key: "first",
        label: tp("firstAuthor"),
        value: pctLocale(authorship.first, authorship.known),
        hint: tp("firstAuthorHint", {
          corresponding: authorship.corresponding,
          last: authorship.last,
          known: authorship.known,
        }),
      });
    }
    if (openAccess.known >= 3) {
      impact.push({
        key: "oa",
        label: tp("openAccessShare"),
        value: pctLocale(openAccess.open, openAccess.known),
        hint: tp("shareHint", {
          part: openAccess.open,
          known: openAccess.known,
        }),
      });
    }
    if (international.known >= 3) {
      impact.push({
        key: "intl",
        label: tp("internationalShare"),
        value: pctLocale(international.international, international.known),
        hint: tp("shareHint", {
          part: international.international,
          known: international.known,
        }),
      });
    }
  }
  const cit = citationRows(stats);
  const pubsByYear = stats?.publicationsByYear ?? [];
  const types = stats?.publicationsByType ?? [];
  const keyTile =
    "rounded-xl border border-accent/20 bg-accent-soft p-4 text-center";

  return (
    <div className="flex flex-col gap-6">
      {!stats ? (
        <Callout variant="warning">{tp("statsUnavailable")}</Callout>
      ) : null}

      <ProfileCard id="key-title" title={tp("keyValues")} icon={Award}>
        <dl className="grid grid-cols-2 gap-3 lg:grid-cols-4">
          {[
            {
              k: "h",
              label: tp("maxHIndex"),
              v: hIndex ? format.number(hIndex.value) : "—",
              src: hIndex?.source,
            },
            {
              k: "c",
              label: tp("maxCitations"),
              v: citations ? format.number(citations.value) : "—",
              src: citations?.source,
            },
            {
              k: "p",
              label: tp("totalPublications"),
              v: format.number(
                s?.totalPublications ?? profile.publicationCount,
              ),
            },
            {
              k: "y",
              label: tp("activeYears"),
              v: s ? format.number(s.activeYears) : "—",
            },
          ].map((x) => (
            <div
              key={x.k}
              className={cn(
                keyTile,
                "flex flex-col-reverse justify-center gap-1",
              )}
            >
              <dt className="text-[0.6875rem] font-bold tracking-wider text-muted uppercase">
                {x.label}
                {x.src ? (
                  <span className="block font-semibold tracking-normal normal-case">
                    {sourceName(x.src)}
                  </span>
                ) : null}
              </dt>
              <dd className="font-serif text-3xl font-black text-accent tabular-nums">
                {x.v}
              </dd>
            </div>
          ))}
        </dl>
        <p className="text-xs text-muted">{tp("keyValuesNote")}</p>
      </ProfileCard>

      <ProfileCard
        id="indices-title"
        title={tp("indicesTitle")}
        icon={BarChart3}
      >
        {sources.length === 0 ? (
          <p className="text-sm text-muted">{tp("noIndices")}</p>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full min-w-[36rem] border-collapse text-start text-sm">
              <thead>
                <tr className="border-b border-border-strong text-[0.6875rem] tracking-wider text-muted uppercase">
                  <th
                    scope="col"
                    className="px-2 pt-1 pb-3 text-start font-bold"
                  >
                    {tp("colSource")}
                  </th>
                  <th
                    scope="col"
                    className="px-2 pt-1 pb-3 text-center font-bold"
                  >
                    {tp("colHIndex")}
                  </th>
                  <th
                    scope="col"
                    className="px-2 pt-1 pb-3 text-center font-bold"
                  >
                    {tp("colI10")}
                  </th>
                  <th
                    scope="col"
                    className="px-2 pt-1 pb-3 text-center font-bold"
                  >
                    {tp("colCitations")}
                  </th>
                  <th
                    scope="col"
                    className="px-2 pt-1 pb-3 text-center font-bold"
                  >
                    {tp("colDocuments")}
                  </th>
                  <th scope="col" className="px-2 pt-1 pb-3 text-end font-bold">
                    {tp("colAsOf")}
                  </th>
                </tr>
              </thead>
              <tbody className="divide-y divide-border">
                {sources.map((src) => {
                  const v = (m: string) => {
                    const n = metricValue(profile.metrics, src, m);
                    return n === null ? "—" : format.number(n);
                  };
                  const dates = profile.metrics
                    .filter((m) => m.source.toUpperCase() === src)
                    .map((m) => toDate(m.asOf))
                    .filter((d): d is Date => d !== null)
                    .sort((a, b) => b.getTime() - a.getTime());
                  return (
                    <tr key={src} className="hover:bg-surface-2/60">
                      <th
                        scope="row"
                        className="px-2 py-3 text-start font-semibold"
                      >
                        <span className="me-2 rounded bg-accent-soft px-1.5 py-0.5 text-[0.625rem] font-bold tracking-widest text-accent uppercase">
                          {sourceShortName(src)}
                        </span>
                        {sourceName(src)}
                      </th>
                      <td className="px-2 py-3 text-center font-bold tabular-nums">
                        {v("h_index")}
                      </td>
                      <td className="px-2 py-3 text-center text-muted tabular-nums">
                        {v("i10")}
                      </td>
                      <td className="px-2 py-3 text-center font-black tabular-nums">
                        {v("citations_total")}
                      </td>
                      <td className="px-2 py-3 text-center font-bold tabular-nums">
                        {v("works_count")}
                      </td>
                      <td className="px-2 py-3 text-end text-xs text-muted">
                        {dates[0]
                          ? format.dateTime(dates[0], { dateStyle: "medium" })
                          : "—"}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </ProfileCard>

      {impact.length > 0 ? (
        <ProfileCard
          id="impact-title"
          title={tp("impactTitle")}
          icon={TrendingUp}
        >
          <dl className="grid grid-cols-2 gap-3 lg:grid-cols-4">
            {impact.map((i) => (
              <div
                key={i.key}
                className="flex flex-col rounded-lg border border-border bg-surface-2/50 p-3"
              >
                <dt className="text-[0.6875rem] tracking-wider text-muted uppercase">
                  {i.label}
                </dt>
                <dd className="font-serif text-xl font-black tabular-nums">
                  {i.value}
                </dd>
                <dd className="text-xs text-muted">{i.hint}</dd>
              </div>
            ))}
          </dl>
        </ProfileCard>
      ) : null}

      {stats && stats.summary.totalPublications === 0 ? (
        <EmptyState icon={BarChart3} title={tp("noStats")} />
      ) : null}

      {pubsByYear.length > 0 || types.length > 0 ? (
        <div className="grid gap-6 lg:grid-cols-2">
          {pubsByYear.length > 0 ? (
            <ProfileCard
              id="pubs-year-title"
              title={tp("publicationsByYear")}
              icon={Activity}
            >
              <YearColumns
                rows={pubsByYear.map((p) => ({
                  year: p.year,
                  values: { n: p.count },
                }))}
                series={[{ key: "n", label: tp("tabPublications") }]}
                summary={tp("publicationsByYearSummary", {
                  from: Math.min(...pubsByYear.map((p) => p.year)),
                  to: Math.max(...pubsByYear.map((p) => p.year)),
                })}
              />
            </ProfileCard>
          ) : null}
          {types.length > 0 ? (
            <ProfileCard
              id="types-title"
              title={tp("typesTitle")}
              icon={BookOpen}
            >
              <ul
                className="flex flex-col gap-3"
                aria-label={tp("typesSummary")}
              >
                {types.map((x) => (
                  <li key={x.code} className="flex flex-col gap-1.5">
                    <div className="flex items-baseline justify-between gap-3 text-sm">
                      <span className="min-w-0 truncate font-medium">
                        {x.label}
                      </span>
                      <span className="shrink-0 font-semibold tabular-nums">
                        {format.number(x.count)}
                      </span>
                    </div>
                    <div
                      className="h-2 overflow-hidden rounded-full bg-surface-2"
                      aria-hidden="true"
                    >
                      <div
                        className="h-full rounded-full bg-accent"
                        style={{
                          width: `${(x.count / types[0]!.count) * 100}%`,
                        }}
                      />
                    </div>
                  </li>
                ))}
              </ul>
            </ProfileCard>
          ) : null}
        </div>
      ) : null}

      {stats &&
      (stats.topVenues.length > 0 || stats.topCoAuthors.length > 0) ? (
        <div className="grid gap-6 lg:grid-cols-2">
          {stats.topVenues.length > 0 ? (
            <ProfileCard
              id="venues-title"
              title={tp("venuesTitle")}
              icon={Newspaper}
            >
              <ol className="flex flex-col divide-y divide-border">
                {stats.topVenues.map((v, i) => (
                  <li
                    key={v.name}
                    className="flex items-center justify-between gap-3 py-2"
                  >
                    <span className="flex min-w-0 items-center gap-3">
                      <span className="flex size-7 shrink-0 items-center justify-center rounded-lg bg-accent-soft text-xs font-bold text-accent">
                        {i + 1}
                      </span>
                      <span className="truncate text-sm font-medium italic">
                        {v.name}
                      </span>
                    </span>
                    <span className="shrink-0 rounded-full bg-accent-soft px-2.5 py-0.5 text-xs font-bold text-accent tabular-nums">
                      {tp("worksCount", { count: v.count })}
                    </span>
                  </li>
                ))}
              </ol>
            </ProfileCard>
          ) : null}
          {stats.topCoAuthors.length > 0 ? (
            <ProfileCard
              id="coauthors-title"
              title={tp("coAuthorsTitle")}
              icon={UsersRound}
            >
              <ol className="flex flex-col divide-y divide-border">
                {stats.topCoAuthors.map((a) => {
                  const face = a.photoUrl ? (
                    // eslint-disable-next-line @next/next/no-img-element
                    <img
                      src={a.photoUrl}
                      alt=""
                      className="size-8 shrink-0 rounded-full border border-border object-cover"
                    />
                  ) : (
                    <AcademicAvatar className="size-8" muted={!a.slug} />
                  );
                  return (
                    <li
                      key={`${a.name}-${a.slug ?? ""}`}
                      className="flex items-center justify-between gap-3 py-2"
                    >
                      <span className="flex min-w-0 items-center gap-3">
                        {face}
                        {a.slug ? (
                          <Link
                            href={`/researchers/${a.slug}`}
                            className="truncate text-sm font-medium hover:text-accent hover:underline"
                          >
                            {a.name}
                          </Link>
                        ) : (
                          <span className="truncate text-sm font-medium">
                            {a.name}
                          </span>
                        )}
                      </span>
                      <span className="shrink-0 rounded-full bg-surface-2 px-2.5 py-0.5 text-xs font-bold tabular-nums">
                        {tp("jointWorks", { count: a.count })}
                      </span>
                    </li>
                  );
                })}
              </ol>
            </ProfileCard>
          ) : null}
        </div>
      ) : null}

      {cit.rows.length > 0 ? (
        <ProfileCard
          id="cit-year-title"
          title={tp("citationsByYear")}
          icon={TrendingUp}
        >
          <YearColumns
            rows={cit.rows}
            series={cit.sources.map((x) => ({
              key: x,
              label: sourceShortName(x),
            }))}
            summary={tp("citationsByYearSummary", {
              from: Math.min(...cit.rows.map((r) => r.year)),
              to: Math.max(...cit.rows.map((r) => r.year)),
            })}
          />
        </ProfileCard>
      ) : null}
    </div>
  );
}
