import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { PeopleAdmin } from "@/features/people/people-admin";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("people");

export default async function PeoplePage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { allowed } = await adminPage(params, PERMISSION.people);
  const t = await getTranslations("people");
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {allowed ? <PeopleAdmin /> : <NoAccess />}
    </>
  );
}
