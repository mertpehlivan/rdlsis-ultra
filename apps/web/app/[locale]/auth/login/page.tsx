import type { Metadata } from "next";
import { getTranslations, setRequestLocale } from "next-intl/server";
import { LoginForm } from "@/features/auth/login-form";
import { redirect } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { getMe } from "@/lib/api/public-config";
import { isAuthenticated } from "@/lib/auth";
import { safeReturnTo } from "@/lib/request-path";

export async function generateMetadata({ params }: { params: Promise<{ locale: AppLocale }> }): Promise<Metadata> {
  const { locale } = await params;
  const t = await getTranslations({ locale, namespace: "meta" });
  return { title: t("loginTitle") };
}

export default async function LoginPage({
  params,
  searchParams,
}: {
  params: Promise<{ locale: AppLocale }>;
  searchParams: Promise<{ returnTo?: string | string[]; expired?: string | string[] }>;
}) {
  const { locale } = await params;
  setRequestLocale(locale);
  const query = await searchParams;
  const raw = query.returnTo;
  const returnTo = safeReturnTo(Array.isArray(raw) ? raw[0] : raw);
  if (isAuthenticated(await getMe())) {
    redirect({ href: returnTo, locale });
  }
  return <LoginForm returnTo={returnTo} sessionExpired={query.expired !== undefined} />;
}
