import { getTranslations } from "next-intl/server";
import { Badge } from "@/components/ui/badge";
import { Link } from "@/i18n/navigation";
import type { WorkRow } from "@/lib/public/types";

const MAX_AUTHORS = 8;

/** One work in a list: linked title, authors, venue, year and type (semantic list item). */
export async function WorkItem({ work, headingLevel = 3 }: { work: WorkRow; headingLevel?: 2 | 3 }) {
  const t = await getTranslations("portal");
  const Heading = `h${headingLevel}` as "h3";
  const authors = work.authors.slice(0, MAX_AUTHORS).join("; ");
  const more = work.authors.length - MAX_AUTHORS;
  return (
    <article className="flex flex-col gap-1.5 py-4">
      <Heading className="font-serif text-lg leading-snug font-semibold">
        <Link href={`/publications/${work.publicId}-${work.slug}`} className="hover:text-accent hover:underline hover:underline-offset-4">
          {work.title ?? t("untitled")}
        </Link>
      </Heading>
      {authors ? (
        <p className="text-sm text-fg/90">
          {authors}
          {more > 0 ? <span className="text-muted">{` ${t("andMore", { count: more })}`}</span> : null}
        </p>
      ) : null}
      <p className="flex flex-wrap items-center gap-x-2 gap-y-1 text-sm text-muted">
        {work.venue ? <span className="italic">{work.venue}</span> : null}
        {work.year ? <span>{work.year}</span> : null}
        {work.type ? <Badge variant="outline">{work.type}</Badge> : null}
        {work.doi ? (
          <a href={`https://doi.org/${work.doi}`} className="font-mono text-xs text-accent hover:underline" rel="noopener noreferrer">
            {`doi:${work.doi}`}
          </a>
        ) : null}
      </p>
    </article>
  );
}

/** A list of works with dividers. */
export async function WorkList({ works, headingLevel = 3 }: { works: WorkRow[]; headingLevel?: 2 | 3 }) {
  return (
    <ol className="flex flex-col divide-y divide-border">
      {works.map((w) => (
        <li key={w.publicId}>
          <WorkItem work={w} headingLevel={headingLevel} />
        </li>
      ))}
    </ol>
  );
}
