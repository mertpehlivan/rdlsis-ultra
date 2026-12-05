"use client";

import { useTranslations } from "next-intl";
import { Link, usePathname } from "@/i18n/navigation";
import { cn } from "@/lib/utils";

export const SYSTEM_SECTIONS = [
  { key: "overview", href: "/panel/admin/system" },
  { key: "services", href: "/panel/admin/system/services" },
  { key: "maintenance", href: "/panel/admin/system/maintenance" },
  { key: "backups", href: "/panel/admin/system/backups" },
  { key: "updates", href: "/panel/admin/system/updates" },
  { key: "config", href: "/panel/admin/system/config" },
  { key: "certificates", href: "/panel/admin/system/certificates" },
  { key: "secrets", href: "/panel/admin/system/secrets" },
  { key: "hardening", href: "/panel/admin/system/hardening" },
  { key: "migration", href: "/panel/admin/system/migration" },
  { key: "import", href: "/panel/admin/system/import" },
  { key: "diagnostics", href: "/panel/admin/system/diagnostics" },
  { key: "fleet", href: "/panel/admin/system/fleet" },
  { key: "jobs", href: "/panel/admin/system/jobs" },
  { key: "approvals", href: "/panel/admin/system/approvals" },
] as const;

/** Sub-navigation of the "Sistem" section (wraps instead of scrolling on narrow screens). */
export function SystemNav() {
  const t = useTranslations("system");
  const pathname = usePathname();
  return (
    <nav aria-label={t("sectionNav")}>
      <ul className="flex flex-wrap gap-1.5">
        {SYSTEM_SECTIONS.map((s) => {
          const active = s.key === "overview" ? pathname === s.href : pathname === s.href || pathname.startsWith(`${s.href}/`);
          return (
            <li key={s.key}>
              <Link
                href={s.href}
                aria-current={active ? "page" : undefined}
                className={cn(
                  "inline-flex h-8 items-center rounded-md border px-3 text-sm font-medium transition-colors",
                  active
                    ? "border-accent/40 bg-accent-soft text-accent"
                    : "border-border bg-surface text-muted hover:bg-surface-2 hover:text-fg",
                )}
              >
                {t(`nav.${s.key}`)}
              </Link>
            </li>
          );
        })}
      </ul>
    </nav>
  );
}
