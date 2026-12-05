"use client";

import * as DialogPrimitive from "@radix-ui/react-dialog";
import {
  BarChart3,
  BellRing,
  BookOpenText,
  ClipboardCheck,
  Gauge,
  ListChecks,
  Server,
  Stethoscope,
  Wrench,
  ChartColumnBig,
  Building2,
  Coins,
  Contact,
  FileStack,
  FileSpreadsheet,
  FileText,
  Inbox,
  DatabaseBackup,
  Headset,
  KeyRound,
  LayoutDashboard,
  LifeBuoy,
  ListTree,
  Menu,
  Network,
  RefreshCcwDot,
  Route,
  Lock,
  Mails,
  ScrollText,
  SlidersHorizontal,
  ShieldCheck,
  UserPlus,
  UserRound,
  UsersRound,
  X,
  type LucideIcon,
} from "lucide-react";
import { useTranslations } from "next-intl";
import { Fragment, useState, type ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { useReturnFocus } from "@/components/ui/return-focus";
import { CvNavTree } from "@/features/cv/cv-nav-tree";
import { NotificationBell } from "@/features/notifications/notification-bell";
import { Link, usePathname } from "@/i18n/navigation";
import type { NavIcon, NavSection } from "@/lib/permissions";
import { cn } from "@/lib/utils";
import { ON_BRAND_ACTIONS, ON_BRAND_LOGO } from "./brand";
import { LocaleSwitcher } from "./locale-switcher";
import { ThemeToggle } from "./theme-toggle";
import { UserMenu } from "./user-menu";

const ICONS: Record<NavIcon, LucideIcon> = {
  overview: LayoutDashboard,
  account: UserRound,
  security: KeyRound,
  institution: Building2,
  users: UsersRound,
  roles: ShieldCheck,
  audit: ScrollText,
  cv: BookOpenText,
  inbox: Inbox,
  joinRequests: UserPlus,
  units: Network,
  people: Contact,
  reference: ListTree,
  forms: FileStack,
  maw: RefreshCcwDot,
  cmsPages: FileText,
  redirects: Route,
  stats: BarChart3,
  myStats: ChartColumnBig,
  analytics: SlidersHorizontal,
  periods: Lock,
  reports: FileSpreadsheet,
  exchangeRates: Coins,
  support: LifeBuoy,
  notificationPrefs: BellRing,
  supportDesk: Headset,
  campaigns: Mails,
  backups: DatabaseBackup,
  systemOverview: Gauge,
  systemServices: Server,
  systemMaintenance: Wrench,
  systemDiagnostics: Stethoscope,
  systemJobs: ListChecks,
  systemApprovals: ClipboardCheck,
};

/** Exact match for leaf pages that have children routes of their own (/panel, /panel/account). */
const EXACT = new Set(["/panel", "/panel/account", "/panel/cv", "/panel/admin/analytics", "/panel/admin/system"]);

function isActive(pathname: string, href: string) {
  return pathname === href || (!EXACT.has(href) && pathname.startsWith(href + "/"));
}

export interface PanelShellProps {
  nav: NavSection[];
  user: { displayName: string; email: string; personId?: string | null };
  brand: { name: string; tagline: string; monogram: string; logoUrl: string | null };
  banner?: ReactNode;
  children: ReactNode;
}

function SideNav({ nav, onNavigate }: { nav: NavSection[]; onNavigate?: () => void }) {
  const t = useTranslations("nav");
  const pathname = usePathname();
  return (
    <nav aria-label={t("panelNavigation")} className="flex flex-col gap-6 px-3 py-5">
      {nav.map((section) => (
        <div key={section.key} className="flex flex-col gap-1">
          <p className="px-3 pb-1 text-[0.6875rem] font-bold tracking-[0.08em] text-muted uppercase">{t(section.key)}</p>
          <ul className="flex flex-col gap-0.5">
            {section.items.map((item) => {
              const Icon = ICONS[item.icon];
              const active = isActive(pathname, item.href);
              return (
                <Fragment key={item.href}>
                  <li>
                    <Link
                      href={item.href}
                      onClick={onNavigate}
                      aria-current={active ? "page" : undefined}
                      className={cn(
                        "flex items-center gap-3 rounded-e-md border-s-[3px] px-3 py-2 text-sm transition-colors",
                        active
                          ? "border-accent bg-accent-soft font-semibold text-accent"
                          : "border-transparent text-fg/80 hover:bg-surface-2 hover:text-fg",
                      )}
                    >
                      <Icon className={cn("size-4 shrink-0", active ? "text-accent" : "text-muted")} aria-hidden="true" />
                      {t(item.labelKey)}
                    </Link>
                  </li>
                  {/* record groups are sidebar rows of their own, right after "My CV" */}
                  {item.recordTypes ? <CvNavTree cvHref={item.href} onNavigate={onNavigate} /> : null}
                </Fragment>
              );
            })}
          </ul>
        </div>
      ))}
    </nav>
  );
}

/** Institution mark on the coloured bar at the top of the sidebar. */
function SidebarBrand({ brand }: { brand: PanelShellProps["brand"] }) {
  return (
    <Link href="/" className="flex min-w-0 items-center gap-3 rounded-md text-brand-fg">
      {brand.logoUrl ? (
        // eslint-disable-next-line @next/next/no-img-element
        <img src={brand.logoUrl} alt="" className={cn("size-8 shrink-0 rounded-md object-contain", ON_BRAND_LOGO)} />
      ) : (
        <span
          aria-hidden="true"
          className="flex size-8 shrink-0 items-center justify-center rounded-md bg-brand-fg/15 font-serif text-xs font-semibold"
        >
          {brand.monogram}
        </span>
      )}
      <span className="flex min-w-0 flex-col">
        <span className="truncate font-serif text-sm leading-tight font-semibold">{brand.name}</span>
        <span className="truncate text-xs text-brand-fg/75">{brand.tagline}</span>
      </span>
    </Link>
  );
}

/**
 * Panel frame: persistent sidebar from lg, a slide-in drawer below it (rdl-sis had no mobile
 * navigation), a top bar with language, theme and user menu.
 */
export function PanelShell({ nav, user, brand, banner, children }: PanelShellProps) {
  const t = useTranslations("nav");
  const tc = useTranslations("common");
  const [open, setOpen] = useState(false);
  const drawerFocus = useReturnFocus();

  return (
    <div className="min-h-dvh">
      <a
        href="#main"
        className="sr-only z-50 rounded-md bg-accent px-4 py-2 text-sm font-medium text-accent-fg focus:not-sr-only focus:fixed focus:start-4 focus:top-4"
      >
        {tc("skipToContent")}
      </a>

      <aside className="fixed inset-y-0 start-0 z-30 hidden w-64 flex-col border-e border-border bg-surface lg:flex">
        <div className="flex h-16 items-center bg-brand px-5 [--accent:var(--brand-fg)]">
          <SidebarBrand brand={brand} />
        </div>
        <div className="flex-1 overflow-y-auto">
          <SideNav nav={nav} />
        </div>
      </aside>

      <DialogPrimitive.Root open={open} onOpenChange={setOpen}>
        <DialogPrimitive.Portal>
          <DialogPrimitive.Overlay className="fixed inset-0 z-40 bg-overlay animate-fade-in lg:hidden" />
          <DialogPrimitive.Content
            aria-describedby={undefined}
            onOpenAutoFocus={drawerFocus.onOpenAutoFocus}
            onCloseAutoFocus={drawerFocus.onCloseAutoFocus}
            className="fixed inset-y-0 start-0 z-50 flex w-72 max-w-[85vw] flex-col border-e border-border bg-surface shadow-overlay animate-slide-in-left lg:hidden"
          >
            <div
              className={cn(
                "flex h-16 items-center justify-between gap-2 bg-brand px-4 [--accent:var(--brand-fg)]",
                ON_BRAND_ACTIONS,
              )}
            >
              <DialogPrimitive.Title className="sr-only">{t("panelNavigation")}</DialogPrimitive.Title>
              <SidebarBrand brand={brand} />
              <DialogPrimitive.Close asChild>
                <Button variant="ghost" size="icon-sm" aria-label={t("closeMenu")}>
                  <X aria-hidden="true" />
                </Button>
              </DialogPrimitive.Close>
            </div>
            <div className="flex-1 overflow-y-auto">
              <SideNav nav={nav} onNavigate={() => setOpen(false)} />
            </div>
          </DialogPrimitive.Content>
        </DialogPrimitive.Portal>
      </DialogPrimitive.Root>

      <div className="flex min-h-dvh flex-col lg:ps-64">
        {/* Institution-coloured bar as in rdl-sis; it continues the sidebar's brand strip. */}
        <header
          className={cn(
            "sticky top-0 z-20 flex h-16 items-center gap-2 bg-brand px-3 text-brand-fg shadow-card sm:px-6",
            "[--accent:var(--brand-fg)]",
            ON_BRAND_ACTIONS,
          )}
        >
          <Button
            variant="ghost"
            size="icon"
            className="lg:hidden"
            aria-label={t("openMenu")}
            aria-haspopup="dialog"
            aria-expanded={open}
            onClick={() => setOpen(true)}
          >
            <Menu aria-hidden="true" />
          </Button>
          <div className="min-w-0 flex-1 lg:hidden">
            <p className="truncate font-serif text-sm font-semibold">{brand.name}</p>
          </div>
          <div className={cn("ms-auto flex items-center gap-1", ON_BRAND_ACTIONS)}>
            <NotificationBell />
            <LocaleSwitcher compact />
            <ThemeToggle />
            <UserMenu user={user} />
          </div>
        </header>
        {banner}
        <main id="main" tabIndex={-1} className="flex-1 px-4 py-6 outline-none sm:px-6 lg:px-8 lg:py-8">
          <div className="mx-auto flex w-full max-w-6xl flex-col gap-6">{children}</div>
        </main>
      </div>
    </div>
  );
}
