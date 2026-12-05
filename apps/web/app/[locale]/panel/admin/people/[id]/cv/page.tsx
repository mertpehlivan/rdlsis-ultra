import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { ResearcherCv } from "@/features/cv/researcher-cv";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";
import { managedPersonName } from "@/lib/person-page";

export const generateMetadata = adminMetadata("cv");

export default async function PersonCvPage({ params }: { params: Promise<{ locale: AppLocale; id: string }> }) {
  const { id } = await params;
  const { me, allowed } = await adminPage(params, PERMISSION.people);
  const [t, name] = await Promise.all([getTranslations("cv"), allowed ? managedPersonName(id) : Promise.resolve(null)]);
  return (
    <>
      <PageHeader eyebrow={name ?? undefined} title={t("onBehalfPageTitle")} description={t("onBehalfPageDescription")} />
      {allowed && name ? (
        <ResearcherCv
          personId={id}
          personName={name}
          onBehalf={me.personId !== id}
          inboxHref={`/panel/admin/people/${id}/cv/inbox`}
          cvHref={`/panel/admin/people/${id}/cv`}
        />
      ) : (
        <NoAccess />
      )}
    </>
  );
}
