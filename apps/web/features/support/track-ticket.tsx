"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { Callout } from "@/components/ui/callout";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "@/components/ui/toast";
import { contactApi } from "@/lib/api/endpoints";
import { isApiError } from "@/lib/api/errors";
import { useProblemMessage } from "@/lib/use-messages";
import { TicketThread, usePublicCategoryLabel } from "./support-shared";
import { ReplyBox, TicketFacts } from "./ticket-detail";

/** Follow-up of a contact-form request through the secret tracking link (no account needed). */
export function TrackTicket({ token }: { token: string }) {
  const t = useTranslations("support");
  const tc = useTranslations("contact");
  const problem = useProblemMessage();
  const categoryLabel = usePublicCategoryLabel();
  const queryClient = useQueryClient();
  const key = ["contact", "track", token] as const;
  const ticket = useQuery({ queryKey: key, queryFn: () => contactApi.track(token), retry: false });

  if (ticket.isPending) {
    return (
      <div className="flex flex-col gap-4" aria-busy="true">
        <Skeleton className="h-20 w-full" />
        <Skeleton className="h-40 w-full" />
      </div>
    );
  }
  if (ticket.isError) {
    return isApiError(ticket.error) && ticket.error.status === 404 ? (
      <Callout variant="warning" title={tc("trackInvalidTitle")}>
        {tc("trackInvalidBody")}
      </Callout>
    ) : (
      <Callout variant="danger">{problem(ticket.error)}</Callout>
    );
  }
  const tk = ticket.data;
  return (
    <div className="flex flex-col gap-6">
      <h2 className="font-serif text-xl font-semibold break-words">{tk.subject}</h2>
      <TicketFacts ticket={tk} categoryLabel={categoryLabel} />
      {tk.status === "WAITING_USER" ? <Callout variant="accent">{t("waitingForYou")}</Callout> : null}
      <TicketThread
        ticket={tk}
        viewer="requester"
        labels={{ requester: tk.requesterName || t("thread.you"), staff: () => t("thread.supportTeam") }}
      />
      {tk.status === "CLOSED" ? (
        <Callout variant="info">{tc("trackClosed")}</Callout>
      ) : (
        <ReplyBox
          onSend={async (body) => {
            queryClient.setQueryData(key, await contactApi.reply(token, body));
            toast.success(t("replySent"));
          }}
        />
      )}
    </div>
  );
}
