import { getTranslations } from "next-intl/server";
import type { ReactNode } from "react";
import { NoAccess } from "@/components/layout/no-access";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { PageHeader } from "@/components/ui/page-header";
import { Link } from "@/i18n/navigation";
import { SystemNav } from "./system-nav";

/**
 * Server frame of every "Sistem" page: header, section navigation, and the access gates — no permission →
 * NoAccess; platform.ops.manage is privileged, so a session without verified MFA gets the explanation instead of
 * screens whose every request would be refused.
 */
export async function SystemFrame({
  title,
  description,
  allowed,
  mfaVerified,
  actions,
  children,
}: {
  title: string;
  description?: string;
  allowed: boolean;
  mfaVerified: boolean;
  actions?: ReactNode;
  children: ReactNode;
}) {
  const t = await getTranslations("system.mfa");
  return (
    <>
      <PageHeader title={title} description={description} actions={allowed && mfaVerified ? actions : undefined} />
      {allowed ? <SystemNav /> : null}
      {!allowed ? (
        <NoAccess />
      ) : !mfaVerified ? (
        <Callout
          variant="warning"
          title={t("title")}
          action={
            <Button asChild variant="secondary" size="sm">
              <Link href="/panel/account/security">{t("action")}</Link>
            </Button>
          }
        >
          {t("body")}
        </Callout>
      ) : (
        children
      )}
    </>
  );
}
