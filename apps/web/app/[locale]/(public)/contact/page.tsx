import { Mail, MapPinned } from "lucide-react";
import type { Metadata } from "next";
import { NextIntlClientProvider } from "next-intl";
import { getMessages, getTranslations, setRequestLocale } from "next-intl/server";
import { Breadcrumbs } from "@/components/public/breadcrumbs";
import { Container } from "@/components/public/section";
import { ContactForm } from "@/features/support/contact-form";
import { BASE_CLIENT_NAMESPACES, pickMessages, type Messages } from "@/i18n/messages";
import type { AppLocale } from "@/i18n/routing";
import { getPublicConfig } from "@/lib/api/public-config";
import { resolveText } from "@/lib/localized";
import { pageMetadata } from "@/lib/public/seo";

type Params = Promise<{ locale: AppLocale }>;

export async function generateMetadata({ params }: { params: Params }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "contact" });
  return pageMetadata({ locale, path: "/contact", title: t("title"), description: t("metaDescription") });
}

/** Public contact page: anonymous requests become support tickets once the sender verifies the address. */
export default async function ContactPage({ params }: { params: Params }) {
  const { locale } = await params;
  setRequestLocale(locale);
  const [t, tp, messages, config] = await Promise.all([
    getTranslations("contact"),
    getTranslations("portal"),
    getMessages() as Promise<Messages>,
    getPublicConfig(),
  ]);
  const inst = config?.institution;
  const institution = inst ? resolveText(inst.name, locale, inst.fallbackChain) : null;
  return (
    <Container className="flex flex-col gap-8 py-10">
      <Breadcrumbs
        items={[
          { name: tp("home"), path: "/" },
          { name: t("title"), path: "/contact" },
        ]}
      />
      <header className="flex flex-col gap-3 border-b border-border pb-6">
        <h1 className="font-serif text-3xl font-semibold sm:text-4xl">{t("title")}</h1>
        <p className="max-w-3xl leading-7 text-muted">{t("lead")}</p>
      </header>
      <div className="grid gap-10 lg:grid-cols-[minmax(0,2fr)_minmax(0,1fr)]">
        <NextIntlClientProvider messages={pickMessages(messages, [...BASE_CLIENT_NAMESPACES, "contact", "support"])}>
          <ContactForm />
        </NextIntlClientProvider>
        <aside className="flex flex-col gap-6 text-sm" aria-label={t("asideLabel")}>
          <section className="flex flex-col gap-2 rounded-lg border border-border bg-surface p-5">
            <h2 className="flex items-center gap-2 font-serif text-lg font-semibold">
              <MapPinned className="size-4 text-accent" aria-hidden="true" />
              {t("howItWorksTitle")}
            </h2>
            <ol className="ms-5 flex list-decimal flex-col gap-1.5 leading-6 text-muted">
              <li>{t("step1")}</li>
              <li>{t("step2")}</li>
              <li>{t("step3")}</li>
            </ol>
          </section>
          {inst?.contactEmail ? (
            <section className="flex flex-col gap-2 rounded-lg border border-border bg-surface p-5">
              <h2 className="flex items-center gap-2 font-serif text-lg font-semibold">
                <Mail className="size-4 text-accent" aria-hidden="true" />
                {t("directTitle")}
              </h2>
              <p className="leading-6 text-muted">{t("directBody", { institution: institution ?? "" })}</p>
              <a href={`mailto:${inst.contactEmail}`} className="font-medium break-all text-accent hover:underline">
                {inst.contactEmail}
              </a>
            </section>
          ) : null}
          <p className="leading-6 text-muted">{t("signedInHint")}</p>
        </aside>
      </div>
    </Container>
  );
}
