import type { Metadata } from "next";
import { NextIntlClientProvider } from "next-intl";
import { getMessages, getTranslations, setRequestLocale } from "next-intl/server";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { PageHeader } from "@/components/ui/page-header";
import { ChangePasswordForm } from "@/features/account/change-password-form";
import { LanguageForm } from "@/features/account/language-form";
import { Link } from "@/i18n/navigation";
import { BASE_CLIENT_NAMESPACES, pickMessages, type Messages } from "@/i18n/messages";
import { isAppLocale, type AppLocale } from "@/i18n/routing";
import { requireUser } from "@/lib/auth";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "account" });
  return { title: t("title") };
}

export default async function AccountPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { locale } = await params;
  setRequestLocale(locale);
  const me = await requireUser(locale);
  const [t, tl, tp, messages] = await Promise.all([
    getTranslations("account"),
    getTranslations("locale"),
    getTranslations("panel"),
    getMessages() as Promise<Messages>,
  ]);
  const preferred = isAppLocale(me.locale) ? tl(me.locale) : (me.locale ?? "");

  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      <div className="grid gap-6 lg:grid-cols-5">
        <Card className="lg:col-span-2">
          <CardHeader>
            <CardTitle>{t("profileTitle")}</CardTitle>
          </CardHeader>
          <CardContent>
            <dl className="flex flex-col gap-4 text-sm">
              <div className="flex flex-col gap-0.5">
                <dt className="text-muted">{t("displayName")}</dt>
                <dd className="font-medium">{me.displayName}</dd>
              </div>
              <div className="flex flex-col gap-0.5">
                <dt className="text-muted">{t("email")}</dt>
                <dd className="font-medium break-all">{me.email}</dd>
              </div>
              <div className="flex flex-col gap-1.5">
                <dt className="text-muted">{t("language")}</dt>
                <dd className="sr-only" lang={me.locale ?? undefined}>
                  {preferred}
                </dd>
                <dd>
                  <NextIntlClientProvider messages={pickMessages(messages, [...BASE_CLIENT_NAMESPACES, "account"])}>
                    <LanguageForm current={me.locale} />
                  </NextIntlClientProvider>
                </dd>
                <dd className="text-xs text-muted">{t("languageHint")}</dd>
              </div>
              <div className="flex flex-col gap-1.5">
                <dt className="text-muted">{t("mfa")}</dt>
                <dd className="flex flex-wrap items-center gap-3">
                  <Badge variant={me.mfaEnabled ? "success" : "warning"}>
                    {me.mfaEnabled ? tp("mfaOn") : tp("mfaOff")}
                  </Badge>
                  <Button asChild variant="link" size="sm">
                    <Link href="/panel/account/security">{t("manageSecurity")}</Link>
                  </Button>
                </dd>
              </div>
            </dl>
          </CardContent>
        </Card>
        <div className="lg:col-span-3">
          <NextIntlClientProvider messages={pickMessages(messages, [...BASE_CLIENT_NAMESPACES, "account"])}>
            <ChangePasswordForm email={me.email} />
          </NextIntlClientProvider>
        </div>
      </div>
    </>
  );
}
