import { Lock } from "lucide-react";
import { getTranslations } from "next-intl/server";
import { EmptyState } from "@/components/ui/empty-state";

export async function NoAccess() {
  const t = await getTranslations("pages");
  return (
    <div className="rounded-lg border border-border bg-surface">
      <EmptyState icon={Lock} title={t("noAccessTitle")} description={t("noAccessBody")} />
    </div>
  );
}
