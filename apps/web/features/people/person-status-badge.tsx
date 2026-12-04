"use client";

import { useTranslations } from "next-intl";
import { Badge } from "@/components/ui/badge";
import type { PersonStatus } from "@/lib/api/types";

const VARIANT = { ACTIVE: "success", LEFT: "neutral", ERASED: "warning" } as const;

export function PersonStatusBadge({ status }: { status: PersonStatus }) {
  const t = useTranslations("people.status");
  return <Badge variant={VARIANT[status]}>{t(status)}</Badge>;
}
