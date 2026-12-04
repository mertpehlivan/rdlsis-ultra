import { redirect } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";

/** Ticket link in e-mails to signed-in requesters; the panel asks for sign-in when needed. */
export default async function TicketLink({ params }: { params: Promise<{ locale: AppLocale; id: string }> }) {
  const { locale, id } = await params;
  redirect({ href: `/panel/support/${encodeURIComponent(id)}`, locale });
}
