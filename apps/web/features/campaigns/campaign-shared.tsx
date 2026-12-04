"use client";

import { useTranslations } from "next-intl";
import { Badge, type BadgeProps } from "@/components/ui/badge";
import type { CampaignStatus } from "@/lib/api/ops-types";

export const CAMPAIGNS_KEY = ["admin", "communication", "campaigns"] as const;

const STATUS_VARIANT: Record<CampaignStatus, BadgeProps["variant"]> = {
  DRAFT: "outline",
  SCHEDULED: "accent",
  SENDING: "warning",
  SENT: "success",
  CANCELLED: "neutral",
};

export function CampaignStatusBadge({ status }: { status: CampaignStatus }) {
  const t = useTranslations("campaigns.status");
  return <Badge variant={STATUS_VARIANT[status]}>{t(status)}</Badge>;
}

/** Template variables the mailer substitutes per recipient (MailService: {{name}} syntax). */
export const CAMPAIGN_VARIABLES = ["name", "givenName", "familyName", "institution"] as const;
