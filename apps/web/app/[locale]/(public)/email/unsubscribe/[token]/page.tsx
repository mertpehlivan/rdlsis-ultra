import { MailX } from "lucide-react";
import type { Metadata } from "next";
import { NextIntlClientProvider } from "next-intl";
import { getMessages, getTranslations, setRequestLocale } from "next-intl/server";
import { Container } from "@/components/public/section";
import { Callout } from "@/components/ui/callout";
import { UnsubscribeConfirm } from "@/features/notifications/unsubscribe-confirm";
import { BASE_CLIENT_NAMESPACES, pickMessages, type Messages } from "@/i18n/messages";
import type { AppLocale } from "@/i18n/routing";
import { isApiError } from "@/lib/api/errors";
import type { UnsubscribeInfo } from "@/lib/api/ops-types";
import { serverApi } from "@/lib/api/server";

type Params = Promise<{ locale: AppLocale; token: string }>;

export const dynamic = "force-dynamic";

export async function generateMetadata({ params }: { params: Params }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "unsubscribe" });
  return { title: t("title"), robots: { index: false, follow: false } };
}

async function describe(token: string): Promise<UnsubscribeInfo | "invalid" | "error"> {
  try {
    return await serverApi<UnsubscribeInfo>(`/api/v1/public/email/unsubscribe/${encodeURIComponent(token)}`, {
      withSession: false,
    });
  } catch (e) {
    return isApiError(e) && e.status >= 400 && e.status < 500 ? "invalid" : "error";
  }
}

/** Landing page of the signed unsubscribe link in non-essential e-mails (no sign-in needed). */
export default async function UnsubscribePage({ params }: { params: Params }) {
  const { locale, token } = await params;
  setRequestLocale(locale);
  const [t, tm, messages, info] = await Promise.all([
    getTranslations("unsubscribe"),
    getTranslations("notifications.email"),
    getMessages() as Promise<Messages>,
    describe(token),
  ]);
  const categoryLabel = (code: string) => {
    if (code === "announcements" || code === "notifications" || code === "digest" || code === "statistics") {
      return tm(`categories.${code}.label`);
    }
    return t("allCategories");
  };

  return (
    <Container className="flex max-w-2xl flex-col gap-6 py-12">
      <header className="flex items-start gap-4">
        <span className="flex size-12 shrink-0 items-center justify-center rounded-full bg-accent-soft text-accent">
          <MailX className="size-5" aria-hidden="true" />
        </span>
        <div className="flex flex-col gap-1.5">
          <h1 className="font-serif text-2xl font-semibold sm:text-3xl">{t("title")}</h1>
          <p className="text-sm leading-6 text-muted">{t("lead")}</p>
        </div>
      </header>
      {info === "invalid" ? (
        <Callout variant="warning" title={t("invalidTitle")}>
          {t("invalidBody")}
        </Callout>
      ) : info === "error" ? (
        <Callout variant="danger">{t("loadError")}</Callout>
      ) : (
        <section className="flex flex-col gap-5 rounded-lg border border-border bg-surface p-5 shadow-card sm:p-6">
          <dl className="grid gap-4 text-sm sm:grid-cols-2">
            <div className="flex flex-col gap-0.5">
              <dt className="text-muted">{t("address")}</dt>
              <dd className="font-medium break-all">{info.email}</dd>
            </div>
            <div className="flex flex-col gap-0.5">
              <dt className="text-muted">{t("category")}</dt>
              <dd className="font-medium">{categoryLabel(info.category)}</dd>
            </div>
          </dl>
          <NextIntlClientProvider messages={pickMessages(messages, [...BASE_CLIENT_NAMESPACES, "unsubscribe"])}>
            <UnsubscribeConfirm token={token} alreadyDone={info.unsubscribed} />
          </NextIntlClientProvider>
        </section>
      )}
    </Container>
  );
}
