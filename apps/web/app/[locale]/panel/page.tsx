import {
  ArrowRight,
  BarChart3,
  ClipboardCheck,
  Gauge,
  ListChecks,
  Server,
  Stethoscope,
  Wrench,
  Building2,
  DatabaseBackup,
  Headset,
  Mails,
  Contact,
  FileStack,
  FileText,
  ListTree,
  Network,
  RefreshCcwDot,
  Lock,
  Route,
  ScrollText,
  SlidersHorizontal,
  ShieldCheck,
  UsersRound,
  type LucideIcon,
} from "lucide-react";
import { getTranslations, setRequestLocale } from "next-intl/server";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { PageHeader } from "@/components/ui/page-header";
import { Link } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { requireUser } from "@/lib/auth";
import { ADMIN_SECTIONS, navFor, type NavIcon } from "@/lib/permissions";
import { ResearcherOverview } from "@/features/dashboard/researcher-overview";

const ADMIN_ICONS: Partial<Record<NavIcon, LucideIcon>> = {
  institution: Building2,
  users: UsersRound,
  roles: ShieldCheck,
  audit: ScrollText,
  units: Network,
  people: Contact,
  reference: ListTree,
  forms: FileStack,
  maw: RefreshCcwDot,
  cmsPages: FileText,
  redirects: Route,
  stats: BarChart3,
  analytics: SlidersHorizontal,
  periods: Lock,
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

export default async function PanelHome({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { locale } = await params;
  setRequestLocale(locale);
  const me = await requireUser(locale);
  const [t, tn] = await Promise.all([getTranslations("panel"), getTranslations("nav")]);
  const adminItems = navFor(me)
    .filter((s) => ADMIN_SECTIONS.includes(s.key))
    .flatMap((s) => s.items);
  const admin = adminItems.length > 0 ? { items: adminItems } : null;
  const permissionCount = new Set(me.grants.map((g) => g.permission)).size;

  return (
    <>
      <PageHeader
        title={t("welcome", { name: me.displayName })}
        description={me.personId ? t("overviewDescriptionResearcher") : t("overviewDescription")}
      />
      {me.personId ? <ResearcherOverview personId={me.personId} name={me.displayName} mfaEnabled={me.mfaEnabled} /> : null}
      <div className="grid gap-6 lg:grid-cols-3">
        <Card className="lg:col-span-1">
          <CardHeader>
            <CardTitle>{t("profileCardTitle")}</CardTitle>
          </CardHeader>
          <CardContent>
            <dl className="flex flex-col gap-4 text-sm">
              <div className="flex items-center justify-between gap-4">
                <dt className="text-muted">{t("mfaStatus")}</dt>
                <dd>
                  <Badge variant={me.mfaEnabled ? "success" : "warning"}>{me.mfaEnabled ? t("mfaOn") : t("mfaOff")}</Badge>
                </dd>
              </div>
              <div className="flex items-center justify-between gap-4">
                <dt className="text-muted">{tn("roles")}</dt>
                <dd className="font-medium">{t("permissionsCount", { count: permissionCount })}</dd>
              </div>
            </dl>
          </CardContent>
        </Card>
        {admin ? (
          <Card className="lg:col-span-2">
            <CardHeader>
              <CardTitle>{t("quickLinks")}</CardTitle>
            </CardHeader>
            <CardContent>
              <ul className="grid gap-3 sm:grid-cols-2">
                {admin.items.map((item) => {
                  const Icon = ADMIN_ICONS[item.icon] ?? ArrowRight;
                  return (
                    <li key={item.href}>
                      <Link
                        href={item.href}
                        className="group flex items-center gap-3 rounded-md border border-border p-3 transition-colors hover:border-accent/40 hover:bg-accent-soft"
                      >
                        <span className="flex size-9 items-center justify-center rounded-md bg-surface-2 text-accent">
                          <Icon className="size-4" aria-hidden="true" />
                        </span>
                        <span className="flex-1 text-sm font-medium">{tn(item.labelKey)}</span>
                        <ArrowRight className="size-4 text-muted group-hover:text-accent" aria-hidden="true" />
                      </Link>
                    </li>
                  );
                })}
              </ul>
            </CardContent>
          </Card>
        ) : null}
      </div>
      {me.personId ? null : (
        <Callout
          variant="accent"
          title={t("cvCardTitle")}
          action={
            <Button asChild variant="secondary" size="sm">
              <Link href="/panel/cv">{t("cvCardAction")}</Link>
            </Button>
          }
        >
          {t("cvCardNoPerson")}
        </Callout>
      )}
    </>
  );
}
