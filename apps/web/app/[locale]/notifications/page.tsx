import { redirect } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";

export const dynamic = "force-dynamic";

/** Target of the "notifications" link in notification e-mails (server-side path vocabulary). */
export default async function NotificationsLink({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { locale } = await params;
  redirect({ href: "/panel/notifications", locale });
}
