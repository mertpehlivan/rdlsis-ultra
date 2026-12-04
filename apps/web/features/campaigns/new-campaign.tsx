"use client";

import { useRouter } from "@/i18n/navigation";
import type { LocaleCode } from "@/lib/api/types";
import { CampaignForm } from "./campaign-editor";

/** Creates the draft, then continues on its own page (test send and scheduling need a saved draft). */
export function NewCampaign({ requiredLocales }: { requiredLocales: readonly LocaleCode[] }) {
  const router = useRouter();
  return <CampaignForm campaign={null} requiredLocales={requiredLocales} onSaved={(c) => router.replace(`/panel/admin/communication/${c.id}`)} />;
}
