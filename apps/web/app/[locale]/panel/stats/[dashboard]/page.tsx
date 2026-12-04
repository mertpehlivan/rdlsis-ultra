import { ArrowLeft } from "lucide-react";
import type { Metadata } from "next";
import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { Button } from "@/components/ui/button";
import { EmptyState } from "@/components/ui/empty-state";
import { PageHeader } from "@/components/ui/page-header";
import { DashboardIndex, DashboardView } from "@/features/stats/dashboard-view";
import { Link } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import type { DashboardInfo } from "@/lib/api/analytics-types";
import { serverApi } from "@/lib/api/server";
import { requireUser } from "@/lib/auth";
import { hasPermission, PERMISSION } from "@/lib/permissions";

type Params = Promise<{ locale: AppLocale; dashboard: string }>;

async function dashboards(locale: string): Promise<DashboardInfo[]> {
  try {
    return await serverApi<DashboardInfo[]>("/api/v1/analytics/dashboards", { query: { locale } });
  } catch {
    return [];
  }
}

export async function generateMetadata({ params }: { params: Params }): Promise<Metadata> {
  const { locale, dashboard } = await params;
  const t = await getTranslations({ locale, namespace: "stats" });
  const d = (await dashboards(locale)).find((x) => x.id === dashboard);
  return { title: d ? `${d.title} · ${t("title")}` : t("title") };
}

/** One dashboard (P02–P20), exactly as the server defines it for this session. */
export default async function DashboardRoute({ params }: { params: Params }) {
  const { locale, dashboard } = await params;
  const me = await requireUser(locale);
  const t = await getTranslations("stats");
  if (!hasPermission(me, PERMISSION.statsView)) {
    return (
      <>
        <PageHeader title={t("title")} />
        <NoAccess />
      </>
    );
  }
  const list = await dashboards(locale);
  const d = list.find((x) => x.id === dashboard);
  return (
    <>
      <PageHeader
        eyebrow={d ? `${t("title")} · ${d.id}` : t("title")}
        title={d?.title ?? t("dashboardUnavailableTitle")}
        actions={
          <Button asChild variant="ghost" size="sm">
            <Link href="/panel/stats">
              <ArrowLeft aria-hidden="true" className="rtl:rotate-180" />
              {t("backToOverview")}
            </Link>
          </Button>
        }
      />
      {d ? (
        <DashboardView dashboard={d} />
      ) : (
        <div className="rounded-lg border border-border bg-surface">
          <EmptyState title={t("dashboardUnavailableTitle")} description={t("dashboardUnavailableBody")} />
        </div>
      )}
      <details className="rounded-lg border border-border bg-surface px-4 py-3">
        <summary className="cursor-pointer text-sm font-medium">{t("otherDashboards")}</summary>
        <div className="pt-3">
          <DashboardIndex dashboards={list} current={dashboard} />
        </div>
      </details>
    </>
  );
}
