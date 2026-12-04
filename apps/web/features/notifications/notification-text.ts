"use client";

import { useTranslations } from "next-intl";
import { useCallback } from "react";
import { NOTIFICATION_TYPES, type NotificationItem, type NotificationType } from "@/lib/api/ops-types";
import { safeReturnTo } from "@/lib/safe-url";

export const NOTIFICATIONS_KEY = ["me", "notifications"] as const;
export const UNREAD_KEY = ["me", "notifications", "unread"] as const;

export function isNotificationType(value: string): value is NotificationType {
  return (NOTIFICATION_TYPES as readonly string[]).includes(value);
}

/**
 * The server stores locale-less panel paths ("/panel/cv/inbox", "/panel/reports?job=…", system jobs at
 * "/panel/admin/system/jobs/{id}", approvals at "/panel/admin/system/approvals") and uses the same routes in
 * e-mails. Only same-site /panel paths are followed; anything else opens the list.
 */
export function notificationHref(link: string | null | undefined): string {
  const safe = safeReturnTo(link, "/panel/notifications");
  return safe === "/panel" || safe.startsWith("/panel/") || safe.startsWith("/panel?") ? safe : "/panel/notifications";
}

const OPS_OPERATIONS = [
  "service.restart",
  "maintenance.on",
  "maintenance.off",
  "backup.run",
  "backup.verify",
  "backup.restore",
  "update.run",
  "update.rollback",
  "config.apply",
  "cert.upload",
  "secret.rotate",
  "diag.bundle",
];

function num(value: unknown): number {
  const n = typeof value === "number" ? value : Number(value);
  return Number.isFinite(n) ? n : 0;
}

function str(value: unknown): string {
  return typeof value === "string" ? value : value === null || value === undefined ? "" : String(value);
}

/** Notification sentence in the UI language, built from type + payload (server text as fallback). */
export function useNotificationText(): (n: Pick<NotificationItem, "type" | "payload" | "text">) => string {
  const t = useTranslations("notifications.types");
  const to = useTranslations("notifications.operations");
  return useCallback(
    (n) => {
      const p = n.payload ?? {};
      // OPS_* titles are operation codes ("backup.restore"): shown in words when known.
      const operation = () => {
        const code = str(p.operation ?? p.title);
        return OPS_OPERATIONS.includes(code) ? to(code.replaceAll(".", "_") as Parameters<typeof to>[0]) : str(p.title);
      };
      if (!isNotificationType(n.type)) return n.text ?? n.type;
      switch (n.type) {
        case "INBOX_PENDING":
          return t("INBOX_PENDING", { count: num(p.count) });
        case "COAUTHOR_CONFIRMATION":
          return t("COAUTHOR_CONFIRMATION", { title: str(p.title) });
        case "PARTICIPANT_CONFIRMATION":
          return t("PARTICIPANT_CONFIRMATION", { title: str(p.title) });
        case "HARVEST_FINISHED":
          return t("HARVEST_FINISHED", { count: num(p.count), pending: num(p.pending) });
        case "HARVEST_FAILED":
          return t("HARVEST_FAILED");
        case "SUPPORT_REPLY":
          return t("SUPPORT_REPLY", { reference: str(p.reference) });
        case "SUPPORT_ASSIGNED":
          return t("SUPPORT_ASSIGNED", { reference: str(p.reference) });
        case "SUPPORT_REQUESTER_REPLIED":
          return t("SUPPORT_REQUESTER_REPLIED", { reference: str(p.reference) });
        case "SUPPORT_NEW_TICKET":
          return t("SUPPORT_NEW_TICKET", { reference: str(p.reference) });
        case "REPORT_READY":
          return t("REPORT_READY", { title: str(p.title), days: num(p.count) });
        case "JOIN_REQUEST":
          return t("JOIN_REQUEST", { title: str(p.title) });
        case "OPS_JOB_DONE":
          return t("OPS_JOB_DONE", { title: operation() });
        case "OPS_JOB_FAILED":
          return t("OPS_JOB_FAILED", { title: operation() });
        case "OPS_APPROVAL_REQUESTED":
          return t("OPS_APPROVAL_REQUESTED", { title: operation() });
      }
    },
    [t, to],
  );
}
