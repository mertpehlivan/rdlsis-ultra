import { ShieldAlert } from "lucide-react";
import { NextIntlClientProvider } from "next-intl";
import { getMessages, getTranslations, setRequestLocale } from "next-intl/server";
import type { ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { StatsProvider } from "@/features/stats/context";
import { BASE_CLIENT_NAMESPACES, pickMessages, type Messages } from "@/i18n/messages";
import { Link } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { requireUser } from "@/lib/auth";
import { STATS_NAMESPACES, statsCapabilities } from "@/lib/stats-page";

/** Statistics area: messages for the client islands and the session's capabilities (UI hints only). */
export default async function StatsLayout({ children, params }: { children: ReactNode; params: Promise<{ locale: string }> }) {
  const { locale } = (await params) as { locale: AppLocale };
  setRequestLocale(locale);
  const me = await requireUser(locale);
  const [messages, t] = await Promise.all([getMessages() as Promise<Messages>, getTranslations("stats")]);
  const caps = statsCapabilities(me);
  return (
    <NextIntlClientProvider messages={pickMessages(messages, [...BASE_CLIENT_NAMESPACES, ...STATS_NAMESPACES])}>
      {caps.mfaLocked ? (
        <Callout
          variant="warning"
          title={t("mfaLockedTitle")}
          action={
            <Button asChild size="sm" variant="secondary">
              <Link href="/panel/account/security">
                <ShieldAlert aria-hidden="true" />
                {t("mfaLockedAction")}
              </Link>
            </Button>
          }
        >
          {t("mfaLockedBody")}
        </Callout>
      ) : null}
      <StatsProvider caps={caps}>{children}</StatsProvider>
    </NextIntlClientProvider>
  );
}
