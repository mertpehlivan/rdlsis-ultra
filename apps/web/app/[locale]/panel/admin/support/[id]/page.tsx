import { ArrowLeft } from "lucide-react";
import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { Button } from "@/components/ui/button";
import { PageHeader } from "@/components/ui/page-header";
import { DeskTicket } from "@/features/support/desk-ticket";
import { Link } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("supportDesk");

export default async function DeskTicketPage({ params }: { params: Promise<{ locale: AppLocale; id: string }> }) {
  const { id } = await params;
  const { me, allowed } = await adminPage(params, PERMISSION.support);
  const t = await getTranslations("supportDesk");
  return (
    <>
      <PageHeader
        eyebrow={t("title")}
        title={t("ticketTitle")}
        actions={
          <Button asChild variant="ghost" size="sm">
            <Link href="/panel/admin/support">
              <ArrowLeft aria-hidden="true" className="rtl:rotate-180" />
              {t("backToQueue")}
            </Link>
          </Button>
        }
      />
      {allowed ? (
        <DeskTicket ticketId={id} currentUserId={me.id} />
      ) : (
        <NoAccess />
      )}
    </>
  );
}
