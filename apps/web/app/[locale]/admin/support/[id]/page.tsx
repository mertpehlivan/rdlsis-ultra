import { redirect } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";

/** Support desk link in staff notification e-mails. */
export default async function StaffTicketLink({ params }: { params: Promise<{ locale: AppLocale; id: string }> }) {
  const { locale, id } = await params;
  redirect({ href: `/panel/admin/support/${encodeURIComponent(id)}`, locale });
}
