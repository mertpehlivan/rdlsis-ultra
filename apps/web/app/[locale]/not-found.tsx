import { Compass } from "lucide-react";
import { getTranslations } from "next-intl/server";
import { Button } from "@/components/ui/button";
import { EmptyState } from "@/components/ui/empty-state";
import { Link } from "@/i18n/navigation";

export default async function NotFound() {
  const t = await getTranslations("pages");
  return (
    <main id="main" className="flex min-h-dvh items-center justify-center px-4">
      <EmptyState
        icon={Compass}
        title={<span className="text-2xl">{t("notFoundTitle")}</span>}
        description={t("notFoundBody")}
        action={
          <Button asChild variant="secondary">
            <Link href="/">{t("backHome")}</Link>
          </Button>
        }
      />
    </main>
  );
}
