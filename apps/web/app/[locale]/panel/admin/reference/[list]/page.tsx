import { ArrowLeft } from "lucide-react";
import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { Button } from "@/components/ui/button";
import { PageHeader } from "@/components/ui/page-header";
import { ReferenceItems } from "@/features/reference/reference-items";
import { Link } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage, requiredContentLocales } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("reference");

export default async function ReferenceListPage({ params }: { params: Promise<{ locale: AppLocale; list: string }> }) {
  const { list: raw } = await params;
  const list = decodeURIComponent(raw);
  const { allowed } = await adminPage(params, PERMISSION.reference);
  const [t, required] = await Promise.all([getTranslations("reference"), requiredContentLocales()]);
  return (
    <>
      <PageHeader
        eyebrow={t("title")}
        title={t("itemsTitle", { list })}
        description={t("itemsDescription")}
        actions={
          <Button asChild variant="ghost" size="sm">
            <Link href="/panel/admin/reference">
              <ArrowLeft aria-hidden="true" className="rtl:rotate-180" />
              {t("backToLists")}
            </Link>
          </Button>
        }
      />
      {allowed ? <ReferenceItems list={list} requiredLocales={required} /> : <NoAccess />}
    </>
  );
}
