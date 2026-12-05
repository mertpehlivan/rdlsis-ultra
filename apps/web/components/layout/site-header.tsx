import { LogIn, Search } from "lucide-react";
import { getLocale, getTranslations } from "next-intl/server";
import { Button } from "@/components/ui/button";
import { getPathname, Link } from "@/i18n/navigation";
import { cn } from "@/lib/utils";
import { Brand, ON_BRAND_ACTIONS } from "./brand";
import { LocaleSwitcher } from "./locale-switcher";
import { ThemeToggle } from "./theme-toggle";

export interface SiteHeaderProps {
  institutionName: string;
  shortName?: string | null;
  logoUrl?: string | null;
}

/**
 * Public header. Deliberately session-agnostic so public pages stay cacheable (ISR);
 * the sign-in link leads signed-in users straight on to the panel. The portal sections are
 * plain links (a second, scrollable row on narrow screens) so the header needs no menu script.
 */
export async function SiteHeader({ institutionName, shortName, logoUrl }: SiteHeaderProps) {
  const t = await getTranslations("nav");
  const tc = await getTranslations("common");
  const tp = await getTranslations("portal");
  const tf = await getTranslations("footer");
  const locale = await getLocale();
  const sections = [
    { href: "/researchers", label: tp("researchers") },
    { href: "/publications", label: tp("publications") },
    { href: "/units", label: tp("units") },
    { href: "/contact", label: tf("contact") },
  ];
  const linkClass =
    "inline-flex h-9 shrink-0 items-center rounded-md px-3 text-sm font-medium text-brand-fg/85 hover:bg-brand-fg/10 hover:text-brand-fg";
  // The bar carries the institution colour, as in rdl-sis; focus rings inside it use the bar's foreground.
  return (
    <header className="sticky top-0 z-30 bg-brand text-brand-fg shadow-card [--accent:var(--brand-fg)]">
      <div className="mx-auto flex h-16 max-w-6xl items-center justify-between gap-4 px-4 sm:px-6">
        <Brand name={institutionName} tagline={tc("systemName")} shortName={shortName} logoUrl={logoUrl} onBrand />
        <nav aria-label={t("primary")} className="hidden items-center gap-1 lg:flex">
          {sections.map((s) => (
            <Link key={s.href} href={s.href} className={linkClass}>
              {s.label}
            </Link>
          ))}
        </nav>
        <div className="flex items-center gap-1">
          <div className={cn("flex items-center gap-1", ON_BRAND_ACTIONS)}>
            <Button asChild variant="ghost" size="icon" aria-label={tp("search")}>
              <Link href="/search">
                <Search aria-hidden="true" />
              </Link>
            </Button>
            <LocaleSwitcher />
            <ThemeToggle />
          </div>
          <Button asChild variant="secondary" size="sm" className="ms-1">
            {/* A full page load on purpose: the panel runs under its own nonce-based CSP (lib/csp.ts). */}
            <a href={getPathname({ href: "/panel", locale })} rel="nofollow">
              <LogIn aria-hidden="true" />
              <span className="hidden sm:inline">{t("signIn")}</span>
              <span className="sr-only sm:hidden">{t("signIn")}</span>
            </a>
          </Button>
        </div>
      </div>
      <nav aria-label={t("primary")} className="border-t border-brand-fg/15 lg:hidden">
        <div className="mx-auto flex max-w-6xl gap-1 overflow-x-auto px-2 py-1.5 sm:px-4">
          {sections.map((s) => (
            <Link key={s.href} href={s.href} className={linkClass}>
              {s.label}
            </Link>
          ))}
        </div>
      </nav>
    </header>
  );
}
