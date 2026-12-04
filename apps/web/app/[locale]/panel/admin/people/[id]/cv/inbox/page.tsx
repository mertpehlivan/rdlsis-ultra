import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { PublicationInbox } from "@/features/cv/publication-inbox";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";
import { managedPersonName } from "@/lib/person-page";

export const generateMetadata = adminMetadata("inbox");

export default async function PersonInboxPage({ params }: { params: Promise<{ locale: AppLocale; id: string }> }) {
  const { id } = await params;
  const { me, allowed } = await adminPage(params, PERMISSION.people);
  const [t, name] = await Promise.all([getTranslations("inbox"), allowed ? managedPersonName(id) : Promise.resolve(null)]);
  return (
    <>
      <PageHeader eyebrow={name ?? undefined} title={t("title")} description={t("description")} />
      {allowed && name ? (
        <PublicationInbox
          personId={id}
          personName={name}
          onBehalf={me.personId !== id}
          cvHref={`/panel/admin/people/${id}/cv`}
          identifiersHref={`/panel/admin/people/${id}`}
        />
      ) : (
        <NoAccess />
      )}
    </>
  );
}
