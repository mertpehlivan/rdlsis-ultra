"use client";

import { ArrowLeft, UserCog } from "lucide-react";
import { useTranslations } from "next-intl";
import { Button } from "@/components/ui/button";
import { Link } from "@/i18n/navigation";

/** Persistent notice while a manager edits a researcher's records on their behalf (audited). */
export function OnBehalfBanner({ personId, name }: { personId: string; name: string }) {
  const t = useTranslations("cv");
  return (
    <div
      role="status"
      className="sticky top-16 z-10 -mx-4 flex flex-col gap-2 border-y border-warning/40 bg-warning-soft px-4 py-2.5 text-sm sm:-mx-6 sm:flex-row sm:items-center sm:justify-between sm:px-6 lg:-mx-8 lg:px-8"
    >
      <p className="flex items-start gap-2">
        <UserCog className="mt-0.5 size-4 shrink-0 text-warning" aria-hidden="true" />
        <span>
          <strong className="font-semibold">{t("onBehalfTitle", { name })}</strong> <span className="text-muted">{t("onBehalfBody")}</span>
        </span>
      </p>
      <Button asChild variant="secondary" size="sm">
        <Link href={`/panel/admin/people/${personId}`}>
          <ArrowLeft aria-hidden="true" className="rtl:rotate-180" />
          {t("backToPerson")}
        </Link>
      </Button>
    </div>
  );
}
