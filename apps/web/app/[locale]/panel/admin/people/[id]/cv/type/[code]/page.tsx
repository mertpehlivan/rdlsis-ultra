import { NoAccess } from "@/components/layout/no-access";
import { typeCodeParam } from "@/features/cv/cv-paths";
import { ResearcherCv } from "@/features/cv/researcher-cv";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";
import { managedPersonName } from "@/lib/person-page";

export const generateMetadata = adminMetadata("cv");

/** One record type of a managed person's CV (vekâleten düzenleme). */
export default async function PersonCvTypePage({ params }: { params: Promise<{ locale: AppLocale; id: string; code: string }> }) {
  const { id, code: raw } = await params;
  const code = typeCodeParam(raw);
  const { me, allowed } = await adminPage(params, PERMISSION.people);
  const name = allowed ? await managedPersonName(id) : null;
  return allowed && name ? (
    <ResearcherCv
      key={code}
      personId={id}
      personName={name}
      onBehalf={me.personId !== id}
      inboxHref={`/panel/admin/people/${id}/cv/inbox`}
      cvHref={`/panel/admin/people/${id}/cv`}
      typeCode={code}
    />
  ) : (
    <NoAccess />
  );
}
