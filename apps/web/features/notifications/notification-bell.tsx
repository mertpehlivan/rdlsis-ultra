"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Bell, CheckCheck } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "@/components/ui/toast";
import { Link, useRouter } from "@/i18n/navigation";
import { notificationsApi } from "@/lib/api/endpoints";
import type { NotificationItem } from "@/lib/api/ops-types";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { cn } from "@/lib/utils";
import { NOTIFICATIONS_KEY, UNREAD_KEY, notificationHref, useNotificationText } from "./notification-text";

const RECENT = 8;
/** Modest polling: once a minute while the tab is open, plus a refetch when the window regains focus. */
const POLL_MS = 60_000;

/** Header bell: unread count (polled) and a dropdown of the latest in-app notifications. */
export function NotificationBell() {
  const t = useTranslations("notifications");
  const problem = useProblemMessage();
  const instant = useInstant();
  const text = useNotificationText();
  const router = useRouter();
  const queryClient = useQueryClient();
  const [open, setOpen] = useState(false);

  const unread = useQuery({
    queryKey: UNREAD_KEY,
    queryFn: notificationsApi.unreadCount,
    refetchInterval: POLL_MS,
    refetchIntervalInBackground: false,
    refetchOnWindowFocus: true,
    staleTime: 15_000,
  });
  const recent = useQuery({
    queryKey: [...NOTIFICATIONS_KEY, "recent"],
    queryFn: async () => {
      const page = await notificationsApi.list({ page: 0, size: RECENT });
      // The list carries the current unread count: keep the badge in step with it.
      queryClient.setQueryData(UNREAD_KEY, { unread: page.unread });
      return page;
    },
    enabled: open,
    staleTime: 0,
  });

  const count = unread.data?.unread ?? 0;
  const label = count > 0 ? t("bellLabelUnread", { count }) : t("bellLabel");

  const refresh = async () => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: NOTIFICATIONS_KEY }),
      queryClient.invalidateQueries({ queryKey: UNREAD_KEY }),
    ]);
  };

  const openItem = async (n: NotificationItem) => {
    if (!n.readAt) {
      try {
        await notificationsApi.markRead(n.id);
      } catch {
        // navigation matters more than the read marker; the next poll corrects the count
      }
      void refresh();
    }
    router.push(notificationHref(n.link));
  };

  const readAll = async () => {
    try {
      await notificationsApi.markAllRead();
      await refresh();
      toast.success(t("allRead"));
    } catch (e) {
      toast.error(problem(e));
    }
  };

  return (
    <DropdownMenu open={open} onOpenChange={setOpen}>
      <DropdownMenuTrigger asChild>
        <Button variant="ghost" size="icon" aria-label={label} className="relative">
          <Bell aria-hidden="true" />
          {count > 0 ? (
            <span
              aria-hidden="true"
              className="absolute end-1.5 top-1.5 flex min-w-4.5 items-center justify-center rounded-full bg-danger px-1 text-[0.625rem] leading-4.5 font-semibold text-danger-fg tabular-nums"
            >
              {count > 99 ? "99+" : count}
            </span>
          ) : null}
        </Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent className="w-[min(24rem,calc(100vw-1.5rem))] p-0">
        <div className="flex items-center justify-between gap-3 px-3 py-2.5">
          <DropdownMenuLabel className="p-0 text-sm font-semibold text-fg">{t("title")}</DropdownMenuLabel>
          {count > 0 ? (
            <Button variant="link" size="sm" onClick={readAll}>
              <CheckCheck aria-hidden="true" />
              {t("markAllRead")}
            </Button>
          ) : null}
        </div>
        <DropdownMenuSeparator className="m-0" />
        <div className="max-h-[min(26rem,60dvh)] overflow-y-auto p-1">
          {recent.isPending ? (
            <div className="flex flex-col gap-2 p-2" aria-busy="true">
              <Skeleton className="h-12 w-full" />
              <Skeleton className="h-12 w-full" />
            </div>
          ) : recent.isError ? (
            <p className="p-3 text-sm text-danger">{problem(recent.error)}</p>
          ) : recent.data.items.length === 0 ? (
            <p className="px-3 py-6 text-center text-sm text-muted">{t("empty")}</p>
          ) : (
            recent.data.items.map((n) => (
              <DropdownMenuItem key={n.id} onSelect={() => void openItem(n)} className="items-start gap-3 py-2.5">
                <span
                  aria-hidden="true"
                  className={cn("mt-1.5 size-2 shrink-0 rounded-full", n.readAt ? "bg-transparent" : "bg-accent")}
                />
                <span className="flex min-w-0 flex-1 flex-col gap-0.5">
                  <span className={cn("text-sm leading-5", !n.readAt && "font-medium")}>{text(n)}</span>
                  <span className="text-xs text-muted">
                    {instant(n.createdAt)}
                    {!n.readAt ? <span className="sr-only">{t("unreadMarker")}</span> : null}
                  </span>
                </span>
              </DropdownMenuItem>
            ))
          )}
        </div>
        <DropdownMenuSeparator className="m-0" />
        <div className="p-1">
          <DropdownMenuItem asChild>
            <Link href="/panel/notifications" className="justify-center font-medium text-accent">
              {t("viewAll")}
            </Link>
          </DropdownMenuItem>
        </div>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}
