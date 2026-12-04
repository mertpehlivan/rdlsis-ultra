"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { CheckCircle2, Send } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState, type FormEvent } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Label } from "@/components/ui/label";
import { Skeleton } from "@/components/ui/skeleton";
import { Textarea } from "@/components/ui/input";
import { toast } from "@/components/ui/toast";
import { useRefLabel } from "@/features/reference/ref-options";
import { supportApi } from "@/lib/api/endpoints";
import type { TicketView } from "@/lib/api/ops-types";
import type { Uuid } from "@/lib/api/types";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { SUPPORT_KEY, TicketStatusBadge, TicketThread } from "./support-shared";

/** Requester reply box (portal users and verified contact-form senders). */
export function ReplyBox({ onSend, disabled }: { onSend: (body: string) => Promise<void>; disabled?: boolean }) {
  const t = useTranslations("support");
  const problem = useProblemMessage();
  const id = useId();
  const [body, setBody] = useState("");
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!body.trim()) return;
    setPending(true);
    setError(null);
    try {
      await onSend(body.trim());
      setBody("");
    } catch (err) {
      setError(problem(err));
    } finally {
      setPending(false);
    }
  };

  return (
    <form onSubmit={submit} noValidate className="flex flex-col gap-3 rounded-lg border border-border bg-surface p-4 shadow-card">
      {error ? <Callout variant="danger">{error}</Callout> : null}
      <Label htmlFor={id}>{t("replyLabel")}</Label>
      <Textarea id={id} rows={5} maxLength={10000} value={body} disabled={disabled} onChange={(e) => setBody(e.target.value)} />
      <div className="flex justify-end">
        <Button type="submit" loading={pending} disabled={disabled || !body.trim()}>
          <Send aria-hidden="true" />
          {t("sendReply")}
        </Button>
      </div>
    </form>
  );
}

/** Summary list of a ticket for requesters (reference, category, status, dates). */
export function TicketFacts({ ticket, categoryLabel }: { ticket: TicketView; categoryLabel: (code: string) => string }) {
  const t = useTranslations("support");
  const instant = useInstant();
  return (
    <dl className="grid gap-4 rounded-lg border border-border bg-surface p-4 text-sm shadow-card sm:grid-cols-2 lg:grid-cols-4">
      <div className="flex flex-col gap-0.5">
        <dt className="text-muted">{t("reference")}</dt>
        <dd className="font-mono font-medium">{ticket.reference}</dd>
      </div>
      <div className="flex flex-col gap-0.5">
        <dt className="text-muted">{t("category")}</dt>
        <dd>{categoryLabel(ticket.categoryCode)}</dd>
      </div>
      <div className="flex flex-col items-start gap-1">
        <dt className="text-muted">{t("colStatus")}</dt>
        <dd>
          <TicketStatusBadge status={ticket.status} />
        </dd>
      </div>
      <div className="flex flex-col gap-0.5">
        <dt className="text-muted">{t("createdAt")}</dt>
        <dd>{instant(ticket.createdAt)}</dd>
      </div>
    </dl>
  );
}

export function TicketDetail({ ticketId }: { ticketId: Uuid }) {
  const t = useTranslations("support");
  const problem = useProblemMessage();
  const categoryLabel = useRefLabel("support_category");
  const queryClient = useQueryClient();
  const key = [...SUPPORT_KEY, "ticket", ticketId] as const;
  const ticket = useQuery({ queryKey: key, queryFn: () => supportApi.get(ticketId) });
  const [closing, setClosing] = useState(false);

  if (ticket.isPending) {
    return (
      <div className="flex flex-col gap-4" aria-busy="true">
        <Skeleton className="h-20 w-full" />
        <Skeleton className="h-40 w-full" />
      </div>
    );
  }
  if (ticket.isError) return <Callout variant="danger">{problem(ticket.error)}</Callout>;
  const tk = ticket.data;
  const closed = tk.status === "CLOSED";

  const update = (next: TicketView) => {
    queryClient.setQueryData(key, next);
    void queryClient.invalidateQueries({ queryKey: [...SUPPORT_KEY, "mine"] });
  };

  return (
    <div className="flex flex-col gap-6">
      <h2 className="font-serif text-xl font-semibold break-words">{tk.subject}</h2>
      <TicketFacts ticket={tk} categoryLabel={categoryLabel} />
      {tk.status === "WAITING_USER" ? <Callout variant="accent">{t("waitingForYou")}</Callout> : null}
      {tk.status === "RESOLVED" ? <Callout variant="success">{t("resolvedNotice")}</Callout> : null}
      <TicketThread ticket={tk} viewer="requester" labels={{ requester: t("thread.you"), staff: () => t("thread.supportTeam") }} />
      {closed ? (
        <Callout variant="info">{t("closedNotice")}</Callout>
      ) : (
        <>
          <ReplyBox
            onSend={async (body) => {
              update(await supportApi.reply(tk.id, body));
              toast.success(t("replySent"));
            }}
          />
          <div className="flex justify-end">
            <Button variant="secondary" onClick={() => setClosing(true)}>
              <CheckCircle2 aria-hidden="true" />
              {t("closeTicket")}
            </Button>
          </div>
        </>
      )}
      <ConfirmDialog
        open={closing}
        onOpenChange={setClosing}
        title={t("closeTitle")}
        description={t("closeDescription", { reference: tk.reference })}
        confirmLabel={t("closeTicket")}
        onConfirm={async () => {
          update(await supportApi.close(tk.id));
          toast.success(t("closed"));
        }}
      />
    </div>
  );
}
