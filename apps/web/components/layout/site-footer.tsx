import { getTranslations } from "next-intl/server";
import { Link } from "@/i18n/navigation";
import { safeHttpUrl } from "@/lib/safe-url";

export interface SiteFooterProps {
  institutionName: string;
  contactEmail?: string | null;
  rorId?: string | null;
  /** Published CMS pages (about, contact, accessibility…) as locale-less paths. */
  pages?: { href: string; title: string }[];
}

/** OAI-PMH base URL (rewritten to the API by next.config.ts; not an app page). */
const OAI_IDENTIFY = "/oai?verb=Identify";

export async function SiteFooter({ institutionName, contactEmail, rorId, pages = [] }: SiteFooterProps) {
  const t = await getTranslations("footer");
  const tc = await getTranslations("common");
  const rorUrl = safeHttpUrl(rorId ? (rorId.startsWith("https://") ? rorId : `https://ror.org/${rorId}`) : null);
  const linkClass = "underline-offset-4 hover:text-fg hover:underline";
  return (
    <footer className="border-t border-border bg-surface">
      <div className="mx-auto flex max-w-6xl flex-col gap-4 px-4 py-8 text-sm text-muted sm:px-6">
        {pages.length > 0 ? (
          <nav aria-label={t("pagesNav")}>
            <ul className="flex flex-wrap gap-x-5 gap-y-2">
              {pages.map((p) => (
                <li key={p.href}>
                  <Link className={linkClass} href={p.href}>
                    {p.title}
                  </Link>
                </li>
              ))}
            </ul>
          </nav>
        ) : null}
        <div className="flex flex-col gap-4 sm:flex-row sm:items-center sm:justify-between">
          <p>{t("copyright", { year: new Date().getFullYear(), institution: institutionName })}</p>
          <ul className="flex flex-wrap items-center gap-x-5 gap-y-2">
            <li>
              <Link className={linkClass} href="/contact">
                {t("contact")}
              </Link>
            </li>
            {contactEmail ? (
              <li>
                <a className={linkClass} href={`mailto:${contactEmail}`}>
                  {t("email")}
                </a>
              </li>
            ) : null}
            {rorUrl ? (
              <li>
                <a className={linkClass} href={rorUrl} rel="noopener">
                  {t("ror")}
                </a>
              </li>
            ) : null}
            <li>
              <a className={linkClass} href={OAI_IDENTIFY} rel="nofollow">
                {t("oai")}
              </a>
            </li>
            <li>{t("poweredBy", { app: tc("appName") })}</li>
          </ul>
        </div>
      </div>
    </footer>
  );
}
