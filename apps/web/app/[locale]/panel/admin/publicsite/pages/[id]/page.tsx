import type { Metadata } from "next";
import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { CmsEditor } from "@/features/publicsite/cms-editor";
import type { AppLocale } from "@/i18n/routing";
import { adminPage, requiredContentLocales } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";
import { CMS_KINDS, type CmsKind } from "@/lib/public/types";

type Params = Promise<{ locale: AppLocale; id: string }>;

export async function generateMetadata({ params }: { params: Params }): Promise<Metadata> {
  const { locale, id } = await params;
  const t = await getTranslations({ locale, namespace: "publicsite" });
  return { title: id === "new" ? t("newContent") : t("editTitle") };
}

export default async function CmsPageEditor({
  params,
  searchParams,
}: {
  params: Params;
  searchParams: Promise<Record<string, string | string[] | undefined>>;
}) {
  const { id } = await params;
  const { allowed } = await adminPage(params, PERMISSION.publicsite);
  const kindParam = (await searchParams).kind;
  const kind = CMS_KINDS.find((k) => k === kindParam);
  const [t, required] = await Promise.all([getTranslations("publicsite"), requiredContentLocales()]);
  return (
    <>
      <PageHeader title={id === "new" ? t("newContent") : t("editTitle")} description={t("editorDescription")} />
      {allowed ? <CmsEditor id={id} initialKind={kind as CmsKind | undefined} requiredLocales={required} /> : <NoAccess />}
    </>
  );
}
