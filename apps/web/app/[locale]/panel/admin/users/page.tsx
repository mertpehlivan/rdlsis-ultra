import { getTranslations } from "next-intl/server";
import { NoAccess } from "@/components/layout/no-access";
import { PageHeader } from "@/components/ui/page-header";
import { UsersAdmin } from "@/features/users/users-admin";
import type { AppLocale } from "@/i18n/routing";
import { adminMetadata, adminPage } from "@/lib/admin-page";
import { hasPermission, PERMISSION } from "@/lib/permissions";

export const generateMetadata = adminMetadata("users");

export default async function UsersPage({ params }: { params: Promise<{ locale: AppLocale }> }) {
  const { me, allowed } = await adminPage(params, PERMISSION.users);
  const t = await getTranslations("users");
  return (
    <>
      <PageHeader title={t("title")} description={t("description")} />
      {allowed ? <UsersAdmin canManageRoles={hasPermission(me, PERMISSION.roles)} /> : <NoAccess />}
    </>
  );
}
