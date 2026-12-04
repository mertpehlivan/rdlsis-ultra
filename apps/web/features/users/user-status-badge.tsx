"use client";

import { useTranslations } from "next-intl";
import { Badge } from "@/components/ui/badge";
import type { UserStatus } from "@/lib/api/types";

const VARIANT = { ACTIVE: "success", INVITED: "accent", DISABLED: "neutral" } as const;

export function UserStatusBadge({ status }: { status: UserStatus }) {
  const t = useTranslations("users.status");
  return <Badge variant={VARIANT[status]}>{t(status)}</Badge>;
}
