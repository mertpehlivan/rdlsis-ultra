import { ArrowLeft } from "lucide-react";
import type { Metadata } from "next";
import { NextIntlClientProvider } from "next-intl";
import { getMessages, getTranslations, setRequestLocale } from "next-intl/server";
import { Button } from "@/components/ui/button";
import { PageHeader } from "@/components/ui/page-header";
import { TicketDetail } from "@/features/support/ticket-detail";
import { Link } from "@/i18n/navigation";
import { BASE_CLIENT_NAMESPACES, pickMessages, type Messages } from "@/i18n/messages";
import type { AppLocale } from "@/i18n/routing";
import { requireUser } from "@/lib/auth";

type Params = Promise<{ locale: AppLocale; id: string }>;

export async function generateMetadata({ params }: { params: Params }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "support" });
  return { title: t("ticketTitle") };
}

export default async function SupportTicketPage({ params }: { params: Params }) {
  const { locale, id } = await params;
  setRequestLocale(locale);
  await requireUser(locale);
  const [t, messages] = await Promise.all([getTranslations("support"), getMessages() as Promise<Messages>]);
  return (
    <>
      <PageHeader
        eyebrow={t("title")}
        title={t("ticketTitle")}
        actions={
          <Button asChild variant="ghost" size="sm">
            <Link href="/panel/support">
              <ArrowLeft aria-hidden="true" className="rtl:rotate-180" />
              {t("backToList")}
            </Link>
          </Button>
        }
      />
      <NextIntlClientProvider messages={pickMessages(messages, [...BASE_CLIENT_NAMESPACES, "support"])}>
        <TicketDetail ticketId={id} />
      </NextIntlClientProvider>
    </>
  );
}
