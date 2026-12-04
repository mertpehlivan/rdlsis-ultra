import type { Metadata } from "next";
import { getTranslations, setRequestLocale } from "next-intl/server";
import { Settings2 } from "lucide-react";
import { Button } from "@/components/ui/button";
import { PageHeader } from "@/components/ui/page-header";
import { NotificationsList } from "@/features/notifications/notifications-list";
import { Link } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { requireUser } from "@/lib/auth";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "notifications" });
  return { title: t("title") };
}

export default async function NotificationsPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { locale } = await params;
  setRequestLocale(locale);
  await requireUser(locale);
  const t = await getTranslations("notifications");
  return (
    <>
      <PageHeader
        title={t("title")}
        description={t("description")}
        actions={
          <Button asChild variant="secondary" size="sm">
            <Link href="/panel/account/notifications">
              <Settings2 aria-hidden="true" />
              {t("preferencesLink")}
            </Link>
          </Button>
        }
      />
      <NotificationsList />
    </>
  );
}
