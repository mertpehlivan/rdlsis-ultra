"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { BellOff, Check, CheckCheck, ChevronLeft, ChevronRight } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { EmptyState } from "@/components/ui/empty-state";
import { Label } from "@/components/ui/label";
import { Skeleton } from "@/components/ui/skeleton";
import { Switch } from "@/components/ui/switch";
import { toast } from "@/components/ui/toast";
import { Link } from "@/i18n/navigation";
import { notificationsApi } from "@/lib/api/endpoints";
import type { NotificationItem } from "@/lib/api/ops-types";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { cn } from "@/lib/utils";
import { NOTIFICATIONS_KEY, UNREAD_KEY, notificationHref, useNotificationText } from "./notification-text";

const SIZE = 20;

/** Full notification centre: all in-app notifications, newest first, with read markers. */
export function NotificationsList() {
  const t = useTranslations("notifications");
  const tui = useTranslations("ui");
  const problem = useProblemMessage();
  const instant = useInstant();
  const text = useNotificationText();
  const queryClient = useQueryClient();
  const [page, setPage] = useState(0);
  const [unreadOnly, setUnreadOnly] = useState(false);
  const list = useQuery({
    queryKey: [...NOTIFICATIONS_KEY, "page", page, unreadOnly],
    queryFn: () => notificationsApi.list({ page, size: SIZE, unreadOnly }),
  });

  const refresh = async () => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: NOTIFICATIONS_KEY }),
      queryClient.invalidateQueries({ queryKey: UNREAD_KEY }),
    ]);
  };

  const markRead = async (n: NotificationItem) => {
    try {
      await notificationsApi.markRead(n.id);
      await refresh();
    } catch (e) {
      toast.error(problem(e));
    }
  };

  const readAll = async () => {
    try {
      const r = await notificationsApi.markAllRead();
      await refresh();
      toast.success(t("markedRead", { count: r.updated }));
    } catch (e) {
      toast.error(problem(e));
    }
  };

  const total = list.data?.total ?? 0;
  const pages = Math.max(1, Math.ceil(total / SIZE));
  const unread = list.data?.unread ?? 0;

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <p className="text-sm text-muted" aria-live="polite">
          {list.isPending ? t("loading") : t("unreadSummary", { count: unread })}
        </p>
        <div className="flex flex-wrap items-center gap-4">
          <div className="flex items-center gap-2">
            <Switch
              id="unread-only"
              checked={unreadOnly}
              onCheckedChange={(v) => {
                setUnreadOnly(v);
                setPage(0);
              }}
            />
            <Label htmlFor="unread-only">{t("unreadOnly")}</Label>
          </div>
          <Button variant="secondary" size="sm" onClick={readAll} disabled={unread === 0}>
            <CheckCheck aria-hidden="true" />
            {t("markAllRead")}
          </Button>
        </div>
      </div>

      {list.isError ? <Callout variant="danger">{problem(list.error)}</Callout> : null}

      <div className="overflow-hidden rounded-lg border border-border bg-surface shadow-card">
        {list.isPending ? (
          <div className="flex flex-col gap-3 p-4" aria-busy="true">
            <Skeleton className="h-14 w-full" />
            <Skeleton className="h-14 w-full" />
            <Skeleton className="h-14 w-full" />
          </div>
        ) : !list.data || list.data.items.length === 0 ? (
          <EmptyState icon={BellOff} title={unreadOnly ? t("noUnread") : t("empty")} description={t("emptyBody")} />
        ) : (
          <ul className="flex flex-col divide-y divide-border">
            {list.data.items.map((n) => (
              <li key={n.id} className={cn("flex flex-col gap-2 p-4 sm:flex-row sm:items-start sm:gap-4", !n.readAt && "bg-accent-soft/40")}>
                <span
                  aria-hidden="true"
                  className={cn("mt-2 hidden size-2 shrink-0 rounded-full sm:block", n.readAt ? "bg-border-strong" : "bg-accent")}
                />
                <div className="flex min-w-0 flex-1 flex-col gap-1">
                  <Link
                    href={notificationHref(n.link)}
                    onClick={() => (n.readAt ? undefined : void notificationsApi.markRead(n.id).then(refresh).catch(() => undefined))}
                    className={cn("text-sm leading-6 hover:text-accent hover:underline", !n.readAt && "font-medium")}
                  >
                    {text(n)}
                  </Link>
                  <p className="text-xs text-muted">
                    {instant(n.createdAt)}
                    <span className="sr-only">{n.readAt ? t("readMarker") : t("unreadMarker")}</span>
                  </p>
                </div>
                {!n.readAt ? (
                  <Button variant="ghost" size="sm" onClick={() => markRead(n)} className="self-start">
                    <Check aria-hidden="true" />
                    {t("markRead")}
                  </Button>
                ) : null}
              </li>
            ))}
          </ul>
        )}
      </div>

      {total > SIZE ? (
        <nav aria-label={tui("paginationLabel")} className="flex items-center justify-between gap-3">
          <Button variant="secondary" size="sm" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>
            <ChevronLeft aria-hidden="true" className="rtl:rotate-180" />
            {tui("previousPage")}
          </Button>
          <span className="text-sm text-muted">{tui("pageOf", { page: page + 1, pages })}</span>
          <Button variant="secondary" size="sm" disabled={page + 1 >= pages} onClick={() => setPage((p) => p + 1)}>
            {tui("nextPage")}
            <ChevronRight aria-hidden="true" className="rtl:rotate-180" />
          </Button>
        </nav>
      ) : null}
    </div>
  );
}
