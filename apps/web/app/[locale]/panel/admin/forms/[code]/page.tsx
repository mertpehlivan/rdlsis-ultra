import { ArrowLeft } from "lucide-react";
import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { Button } from "@/components/ui/button";
import { PageHeader } from "@/components/ui/page-header";
import { FormEditor } from "@/features/forms/form-editor";
import { Link } from "@/i18n/navigation";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage, requiredContentLocales } from "@/lib/admin-page";
import { PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("forms");

export default async function FormEditorPage({ params }: { params: Promise<{ locale: AppLocale; code: string }> }) {
  const { code: raw } = await params;
  const code = decodeURIComponent(raw);
  const { allowed } = await adminPage(params, PERMISSION.forms);
  const [t, required] = await Promise.all([getTranslations("forms"), requiredContentLocales()]);
  return (
    <>
      <PageHeader
        eyebrow={t("title")}
        title={t("editorTitle")}
        description={t("editorDescription")}
        actions={
          <Button asChild variant="ghost" size="sm">
            <Link href="/panel/admin/forms">
              <ArrowLeft aria-hidden="true" className="rtl:rotate-180" />
              {t("backToTypes")}
            </Link>
          </Button>
        }
      />
      {allowed ? <FormEditor code={code} requiredLocales={required} /> : <NoAccess />}
    </>
  );
}
