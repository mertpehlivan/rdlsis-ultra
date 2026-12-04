import { ArrowLeft } from "lucide-react";
import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { Button } from "@/components/ui/button";
import { PageHeader } from "@/components/ui/page-header";
import { PersonDetail } from "@/features/people/person-detail";
import { Link } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage, requiredContentLocales } from "@/lib/admin-page";
import { hasInstitutionWide, hasPermission, PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("people");

export default async function PersonPage({ params }: { params: Promise<{ locale: AppLocale; id: string }> }) {
  const { id } = await params;
  const { me, allowed } = await adminPage(params, PERMISSION.people);
  const [t, required] = await Promise.all([getTranslations("people"), requiredContentLocales()]);
  return (
    <>
      <PageHeader
        eyebrow={t("title")}
        title={t("detailTitle")}
        description={t("detailDescription")}
        actions={
          <Button asChild variant="ghost" size="sm">
            <Link href="/panel/admin/people">
              <ArrowLeft aria-hidden="true" className="rtl:rotate-180" />
              {t("backToList")}
            </Link>
          </Button>
        }
      />
      {allowed ? (
        <PersonDetail
          personId={id}
          requiredLocales={required}
          canManageRoles={hasPermission(me, PERMISSION.roles)}
          canInvite={hasPermission(me, PERMISSION.users)}
          canErase={hasInstitutionWide(me, PERMISSION.people)}
        />
      ) : (
        <NoAccess />
      )}
    </>
  );
}
