import { getFormatter, getTranslations } from "next-intl/server";
import type { PublicRecordRow } from "@/lib/public/types";

/** "2024-01-01" / "2024-01" / "2024" → a month-year (or year) label in the UI locale; anything else as given. */
function partialDate(
  value: string | null,
  format: Awaited<ReturnType<typeof getFormatter>>,
): string | null {
  if (!value) return null;
  const m = /^(\d{4})(?:-(\d{2}))?/.exec(value);
  if (!m) return value;
  if (!m[2]) return m[1];
  return format.dateTime(
    new Date(Date.UTC(Number(m[1]), Number(m[2]) - 1, 1)),
    {
      year: "numeric",
      month: "short",
      timeZone: "UTC",
    },
  );
}

/**
 * One record type of a public CV as a list: title, the labelled facts the record has (type, role, institution or
 * funder, student) and its date — period, single date or academic year.
 */
export async function RecordList({ items }: { items: PublicRecordRow[] }) {
  const [tp, format] = await Promise.all([
    getTranslations("portal.profile"),
    getFormatter(),
  ]);
  return (
    <ul className="flex flex-col divide-y divide-border">
      {items.map((r) => {
        const start = partialDate(r.periodStart, format);
        const end = r.ongoing
          ? tp("recordOngoing")
          : partialDate(r.periodEnd, format);
        const when =
          start && end && start !== end
            ? `${start} – ${end}`
            : (start ??
              partialDate(r.eventDate, format) ??
              r.academicYear ??
              null);
        const facts = [
          r.subType,
          r.role,
          r.studentName,
          r.institution ?? r.funder ?? r.grantor,
        ].filter((x): x is string => !!x);
        const chips = [r.scope, r.status].filter((x): x is string => !!x);
        return (
          <li
            key={r.publicId}
            className="flex flex-col gap-1.5 py-4 first:pt-0 last:pb-0"
          >
            <div className="flex flex-wrap items-baseline justify-between gap-x-4 gap-y-1">
              <h3 className="min-w-0 font-serif text-base font-semibold">
                {r.title ?? "—"}
              </h3>
              {when ? (
                <p className="shrink-0 text-sm text-muted tabular-nums">
                  {when}
                </p>
              ) : null}
            </div>
            {facts.length > 0 ? (
              <p className="text-sm text-fg/80">{facts.join(" · ")}</p>
            ) : null}
            {chips.length > 0 ? (
              <div className="flex flex-wrap gap-1.5">
                {chips.map((c) => (
                  <span
                    key={c}
                    className="rounded-md border border-border px-1.5 py-0.5 text-xs text-muted"
                  >
                    {c}
                  </span>
                ))}
              </div>
            ) : null}
          </li>
        );
      })}
    </ul>
  );
}
