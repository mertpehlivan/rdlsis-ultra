import { ShieldAlert } from "lucide-react";
import { getTranslations } from "next-intl/server";
import { Button } from "@/components/ui/button";
import { Link } from "@/i18n/navigation";

/**
 * Shown across the panel while the server reports mfaSetupRequired: a privileged role without TOTP, or — under the
 * `all` MFA policy (§9.7) — any account without TOTP (`policy`: no enrolment token needed).
 */
export async function MfaBanner({ policy = false }: { policy?: boolean }) {
  const t = await getTranslations("panel");
  return (
    <div role="region" aria-label={t("mfaBannerTitle")} className="border-b border-warning/40 bg-warning-soft">
      <div className="mx-auto flex max-w-6xl flex-col gap-3 px-4 py-3 sm:flex-row sm:items-center sm:justify-between sm:px-6 lg:px-8">
        <div className="flex items-start gap-3">
          <ShieldAlert className="mt-0.5 size-5 shrink-0 text-warning" aria-hidden="true" />
          <div className="text-sm">
            <p className="font-semibold">{t("mfaBannerTitle")}</p>
            <p className="text-muted">{policy ? t("mfaBannerBodyPolicy") : t("mfaBannerBody")}</p>
          </div>
        </div>
        <Button asChild size="sm" variant="secondary" className="shrink-0">
          <Link href="/panel/account/security">{t("mfaBannerAction")}</Link>
        </Button>
      </div>
    </div>
  );
}
