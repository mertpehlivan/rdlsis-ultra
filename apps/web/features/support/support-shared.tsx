"use client";

import { useQuery } from "@tanstack/react-query";
import { Lock, UserRound, Headset, Info } from "lucide-react";
import { useFormatter, useLocale, useNow, useTranslations } from "next-intl";
import { useCallback } from "react";
import { contactApi } from "@/lib/api/endpoints";
import { Badge, type BadgeProps } from "@/components/ui/badge";
import type { TicketMessage, TicketPriority, TicketStatus, TicketView } from "@/lib/api/ops-types";
import { useInstant } from "@/lib/use-format";
import { cn } from "@/lib/utils";

export const SUPPORT_KEY = ["support"] as const;
export const DESK_KEY = ["support-desk"] as const;

/** Core support categories (reference list support_category): fallback while the institution's list loads. */
export const CORE_CATEGORIES = [
  "core:account",
  "core:profile",
  "core:publications",
  "core:data_correction",
  "core:statistics",
  "core:privacy",
  "core:technical",
  "core:other",
] as const;
type CoreCategory = (typeof CORE_CATEGORIES)[number];
type CategoryKey = CoreCategory extends `core:${infer K}` ? K : never;

function isCoreCategory(code: string): code is CoreCategory {
  return (CORE_CATEGORIES as readonly string[]).includes(code);
}

/** Label of a category from the message catalogue (core codes), else the raw code. */
export function useCoreCategoryLabel(): (code: string) => string {
  const t = useTranslations("support.categories");
  return useCallback((code: string) => (isCoreCategory(code) ? t(code.slice(5) as CategoryKey) : code), [t]);
}

/** Contact-form categories of the institution in the UI language (public endpoint). */
export function useContactCategories() {
  const locale = useLocale();
  return useQuery({
    queryKey: ["public", "contact", "categories", locale],
    queryFn: () => contactApi.categories(locale),
    staleTime: 10 * 60_000,
  });
}

/** Label of a category on public pages: the institution's label, else the core label, else the code. */
export function usePublicCategoryLabel(): (code: string) => string {
  const categories = useContactCategories();
  const core = useCoreCategoryLabel();
  return useCallback(
    (code: string) => categories.data?.find((c) => c.code === code)?.label || core(code),
    [categories.data, core],
  );
}

const STATUS_VARIANT: Record<TicketStatus, BadgeProps["variant"]> = {
  OPEN: "accent",
  IN_PROGRESS: "warning",
  WAITING_USER: "neutral",
  RESOLVED: "success",
  CLOSED: "outline",
};

export function TicketStatusBadge({ status, audience = "requester" }: { status: TicketStatus; audience?: "requester" | "staff" }) {
  const t = useTranslations("support");
  return <Badge variant={STATUS_VARIANT[status]}>{t(audience === "staff" ? `staffStatus.${status}` : `status.${status}`)}</Badge>;
}

const PRIORITY_VARIANT: Record<TicketPriority, BadgeProps["variant"]> = {
  LOW: "outline",
  NORMAL: "neutral",
  HIGH: "warning",
  URGENT: "danger",
};

export function PriorityBadge({ priority }: { priority: TicketPriority }) {
  const t = useTranslations("support");
  return <Badge variant={PRIORITY_VARIANT[priority]}>{t(`priority.${priority}`)}</Badge>;
}

/** SLA state of an open ticket: overdue (no first response in time), due soon, or on track. */
export function SlaBadge({
  slaDueAt,
  firstResponseAt,
  status,
  overdue,
}: {
  slaDueAt: string | number | null;
  firstResponseAt: string | number | null;
  status: TicketStatus;
  overdue: boolean;
}) {
  const t = useTranslations("support.sla");
  const format = useFormatter();
  const now = useNow({ updateInterval: 60_000 });
  if (firstResponseAt || status === "RESOLVED" || status === "CLOSED" || !slaDueAt) {
    return firstResponseAt ? <Badge variant="success">{t("responded")}</Badge> : null;
  }
  const due = new Date(slaDueAt);
  const rel = format.relativeTime(due, now);
  if (overdue || due.getTime() < now.getTime()) {
    return (
      <Badge variant="danger" title={t("overdueHint")}>
        {t("overdue", { when: rel })}
      </Badge>
    );
  }
  const soon = due.getTime() - now.getTime() < 4 * 3600_000;
  return <Badge variant={soon ? "warning" : "outline"}>{t("due", { when: rel })}</Badge>;
}

export interface ThreadLabels {
  requester: string;
  staff: (m: TicketMessage) => string;
}

/**
 * Conversation of a ticket: the opening request followed by the replies. Internal notes (staff only)
 * are visually distinct and announced as such; they never reach requester views (the API filters them).
 */
export function TicketThread({ ticket, labels, viewer }: { ticket: TicketView; labels: ThreadLabels; viewer: "requester" | "staff" }) {
  const t = useTranslations("support.thread");
  const instant = useInstant();
  const opening: TicketMessage = {
    id: `${ticket.id}-opening`,
    createdAt: ticket.createdAt,
    authorKind: "REQUESTER",
    authorUserId: ticket.requesterUserId,
    internal: false,
    body: ticket.body,
  };
  const all = [opening, ...ticket.messages];
  return (
    <ol className="flex flex-col gap-4" aria-label={t("label")}>
      {all.map((m, i) => {
        const fromRequester = m.authorKind === "REQUESTER";
        const system = m.authorKind === "SYSTEM";
        const author = system ? t("system") : fromRequester ? labels.requester : labels.staff(m);
        const mine = (viewer === "requester") === fromRequester && !system;
        const Icon = m.internal ? Lock : system ? Info : fromRequester ? UserRound : Headset;
        return (
          <li
            key={m.id}
            className={cn(
              "flex flex-col gap-2 rounded-lg border p-4 sm:max-w-[85%]",
              m.internal
                ? "border-dashed border-warning/60 bg-warning-soft sm:ms-auto"
                : mine
                  ? "border-accent/30 bg-accent-soft/60 sm:ms-auto"
                  : "border-border bg-surface",
            )}
          >
            <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-sm">
              <span className="flex items-center gap-1.5 font-medium">
                <Icon className={cn("size-4", m.internal ? "text-warning" : "text-muted")} aria-hidden="true" />
                {author}
              </span>
              {m.internal ? (
                <Badge variant="warning">
                  <Lock aria-hidden="true" />
                  {t("internalNote")}
                </Badge>
              ) : null}
              {i === 0 ? <Badge variant="outline">{t("opening")}</Badge> : null}
              <time className="text-xs text-muted" dateTime={new Date(m.createdAt).toISOString()}>
                {instant(m.createdAt)}
              </time>
            </div>
            {m.internal ? <p className="sr-only">{t("internalNoteHint")}</p> : null}
            <div className="text-sm leading-6 break-words whitespace-pre-wrap">{m.body}</div>
          </li>
        );
      })}
    </ol>
  );
}
