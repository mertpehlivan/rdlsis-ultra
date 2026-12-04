import { ExternalLink, Globe, MapPin, Phone } from "lucide-react";
import { getFormatter, getTranslations } from "next-intl/server";
import { languageName, localizedWithLang } from "@/lib/public/text";
import { safeHttpUrl } from "@/lib/safe-url";
import type { PublicContact, PublicEmployment, PublicLanguageSkill, PublicResearchArea } from "@/lib/public/types";

const CEFR = ["A1", "A2", "B1", "B2", "C1", "C2"] as const;
type Cefr = (typeof CEFR)[number];
const SKILLS = ["reading", "writing", "speaking", "listening"] as const;

function isCefr(v: unknown): v is Cefr {
  return typeof v === "string" && (CEFR as readonly string[]).includes(v);
}

function countryName(code: string | null, locale: string): string | null {
  if (!code) return null;
  try {
    return new Intl.DisplayNames([locale], { type: "region" }).of(code.toUpperCase()) ?? code;
  } catch {
    return code;
  }
}

/** Ş4 contact card; rendered only when the researcher made the details public (contact !== null). */
export async function PublicContactCard({ contact }: { contact: PublicContact }) {
  const t = await getTranslations("portal");
  const website = safeHttpUrl(contact.website);
  if (!contact.phone && !contact.office && !website) return null;
  return (
    <section aria-labelledby="contact-title" className="flex flex-col gap-3">
      <h2 id="contact-title" className="font-serif text-xl font-semibold">
        {t("contactTitle")}
      </h2>
      <dl className="flex flex-col gap-3 text-sm">
        {contact.phone ? (
          <div className="flex flex-col ps-7">
            <dt className="relative text-xs text-muted">
              <Phone className="absolute -start-7 top-0.5 size-4 text-muted" aria-hidden="true" />
              {t("contactPhone")}
            </dt>
            <dd>
              <a href={`tel:${contact.phone.replace(/[^\d+]/g, "")}`} className="text-accent hover:underline">
                {contact.phone}
              </a>
            </dd>
          </div>
        ) : null}
        {contact.office ? (
          <div className="flex flex-col ps-7">
            <dt className="relative text-xs text-muted">
              <MapPin className="absolute -start-7 top-0.5 size-4 text-muted" aria-hidden="true" />
              {t("contactOffice")}
            </dt>
            <dd>{contact.office}</dd>
          </div>
        ) : null}
        {website ? (
          <div className="flex min-w-0 flex-col ps-7">
            <dt className="relative text-xs text-muted">
              <Globe className="absolute -start-7 top-0.5 size-4 text-muted" aria-hidden="true" />
              {t("contactWebsite")}
            </dt>
            <dd className="min-w-0">
              <a
                href={website}
                rel="me noopener noreferrer"
                className="inline-flex max-w-full items-center gap-1 break-all text-accent hover:underline"
              >
                {website.replace(/^https?:\/\//, "")}
                <ExternalLink className="size-3 shrink-0" aria-hidden="true" />
                <span className="sr-only">{t("opensExternal")}</span>
              </a>
            </dd>
          </div>
        ) : null}
      </dl>
    </section>
  );
}

/** Ş3 employment history outside the institution, newest first. */
export async function PublicEmploymentList({ items, locale }: { items: PublicEmployment[]; locale: string }) {
  const [t, format] = await Promise.all([getTranslations("portal"), getFormatter()]);
  if (items.length === 0) return null;
  const ym = (year: number | null, month: number | null) =>
    !year ? null : month ? format.dateTime(new Date(year, month - 1, 1), { year: "numeric", month: "long" }) : String(year);
  return (
    <section aria-labelledby="employment-title" className="flex flex-col gap-3">
      <h2 id="employment-title" className="font-serif text-xl font-semibold">
        {t("employmentTitle")}
      </h2>
      <ol className="flex flex-col gap-4 border-s border-border ps-5">
        {items.map((e, i) => {
          const start = ym(e.startYear, e.startMonth);
          const end = e.endYear ? ym(e.endYear, e.endMonth) : t("present");
          const country = countryName(e.countryCode, locale);
          return (
            <li key={`${e.employerName}-${e.startYear ?? "x"}-${i}`} className="relative flex flex-col gap-0.5">
              <span aria-hidden="true" className="absolute -start-[1.6rem] top-2 size-2.5 rounded-full border-2 border-accent bg-surface" />
              <p className="text-sm text-muted">{start ? `${start} – ${end}` : end}</p>
              {e.positionTitle ? <p className="font-medium">{e.positionTitle}</p> : null}
              <p className={e.positionTitle ? "text-sm" : "font-medium"}>
                {e.employerName}
                {country ? <span className="text-muted">{` · ${country}`}</span> : null}
              </p>
              {e.sector ? <p className="text-xs text-muted">{e.sector}</p> : null}
            </li>
          );
        })}
      </ol>
    </section>
  );
}

/** Ş5 language proficiency as a table of CEFR self-assessment levels (descriptors exposed to assistive technology). */
export async function PublicLanguageTable({ items, locale }: { items: PublicLanguageSkill[]; locale: string }) {
  const [t, format] = await Promise.all([getTranslations("portal"), getFormatter()]);
  if (items.length === 0) return null;
  const level = (v: string | null) =>
    isCefr(v) ? (
      <abbr title={t(`cefr.${v}`)} className="font-mono font-semibold no-underline">
        {v}
        <span className="sr-only">{` (${t(`cefr.${v}`)})`}</span>
      </abbr>
    ) : (
      <span className="text-muted">
        <span aria-hidden="true">–</span>
        <span className="sr-only">{t("levelNotStated")}</span>
      </span>
    );
  const anyExam = items.some((l) => l.examCode);
  return (
    <section aria-labelledby="languages-title" className="flex flex-col gap-3">
      <h2 id="languages-title" className="font-serif text-xl font-semibold">
        {t("languagesTitle")}
      </h2>
      <div className="overflow-x-auto rounded-lg border border-border">
        <table className="w-full border-collapse text-sm">
          <caption className="sr-only">{t("languagesCaption")}</caption>
          <thead className="bg-surface-2">
            <tr className="border-b border-border">
              <th scope="col" className="px-3 py-2 text-start font-medium">
                {t("languageColumn")}
              </th>
              {SKILLS.map((s) => (
                <th key={s} scope="col" className="px-3 py-2 text-center font-medium">
                  {t(`skills.${s}`)}
                </th>
              ))}
            </tr>
          </thead>
          <tbody className="divide-y divide-border">
            {items.map((l) => (
              <tr key={l.languageCode}>
                <th scope="row" className="px-3 py-2 text-start font-medium">
                  {l.language ?? languageName(l.languageCode, locale)}
                  {l.nativeSpeaker ? <span className="ms-2 text-xs font-normal text-muted">{t("nativeSpeaker")}</span> : null}
                </th>
                {SKILLS.map((s) => (
                  <td key={s} className="px-3 py-2 text-center">
                    {l.nativeSpeaker && !l[s] ? <span className="text-xs text-muted">{t("nativeShort")}</span> : level(l[s])}
                  </td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {anyExam ? (
        <ul className="flex flex-col gap-1 text-sm text-muted">
          {items
            .filter((l) => l.examCode)
            .map((l) => (
              <li key={`exam-${l.languageCode}`}>
                {t("examLine", {
                  language: l.language ?? languageName(l.languageCode, locale),
                  exam: l.exam ?? l.examCode ?? "",
                  score: l.examScore ?? "–",
                  date: l.examDate ? format.dateTime(new Date(l.examDate), { year: "numeric", month: "long" }) : "–",
                })}
              </li>
            ))}
        </ul>
      ) : null}
      <p className="text-xs text-muted">{t("cefrNote")}</p>
    </section>
  );
}

/** T4 fields of expertise (shown only when the researcher made the section public; the API filters). */
export async function PublicResearchAreas({ items, locale }: { items: PublicResearchArea[]; locale: string }) {
  const t = await getTranslations("portal");
  const rows = items
    .map((a) => ({ area: localizedWithLang(a.area, locale), sub: localizedWithLang(a.subArea, locale), a }))
    .filter((r) => r.area);
  if (rows.length === 0) return null;
  return (
    <section aria-labelledby="areas-title" className="flex flex-col gap-3">
      <h2 id="areas-title" className="font-serif text-xl font-semibold">
        {t("researchAreasTitle")}
      </h2>
      <ul className="flex flex-col gap-4">
        {rows.map(({ area, sub, a }, i) => (
          <li key={i} className="flex flex-col gap-1.5">
            <p className="font-medium break-words">
              <span lang={area!.lang}>{area!.text}</span>
              {sub ? (
                <span lang={sub.lang} className="font-normal text-muted">
                  {` · ${sub.text}`}
                </span>
              ) : null}
            </p>
            {a.classification ? (
              <p className="text-sm text-muted">
                {t("researchField")}
                {": "}
                {a.classification}
              </p>
            ) : null}
            {a.keywords && a.keywords.length > 0 ? (
              <ul className="flex flex-wrap gap-1.5" aria-label={t("keywords")}>
                {a.keywords.map((k) => (
                  <li key={k} className="rounded-full border border-border px-2.5 py-0.5 text-xs">
                    {k}
                  </li>
                ))}
              </ul>
            ) : null}
          </li>
        ))}
      </ul>
    </section>
  );
}
