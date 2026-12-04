"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Lock, MessageSquareReply, Send, UserCheck, UserMinus, UserPlus } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState, type FormEvent } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Combobox } from "@/components/ui/combobox";
import { FormField } from "@/components/ui/form-field";
import { Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "@/components/ui/toast";
import { useRefLabel } from "@/features/reference/ref-options";
import { supportDeskApi } from "@/lib/api/endpoints";
import {
  TICKET_PRIORITIES,
  TICKET_TRANSITIONS,
  type TicketPriority,
  type TicketStatus,
  type TicketView,
} from "@/lib/api/ops-types";
import type { Uuid } from "@/lib/api/types";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { cn } from "@/lib/utils";
import { useStaffNames, useSupportStaff } from "./desk";
import { DESK_KEY, PriorityBadge, SlaBadge, TicketStatusBadge, TicketThread } from "./support-shared";

type Mode = "reply" | "note";
type AfterReply = "auto" | TicketStatus;

export interface DeskTicketProps {
  ticketId: Uuid;
  currentUserId: Uuid;
}

/** Staff view of a ticket: conversation incl. internal notes, public reply vs internal note, assignment, status, priority. */
export function DeskTicket({ ticketId, currentUserId }: DeskTicketProps) {
  const t = useTranslations("supportDesk");
  const ts = useTranslations("support");
  const problem = useProblemMessage();
  const instant = useInstant();
  const categoryLabel = useRefLabel("support_category");
  const queryClient = useQueryClient();
  const key = [...DESK_KEY, "ticket", ticketId] as const;
  const ticket = useQuery({ queryKey: key, queryFn: () => supportDeskApi.get(ticketId) });
  const names = useStaffNames();

  if (ticket.isPending) {
    return (
      <div className="flex flex-col gap-4" aria-busy="true">
        <Skeleton className="h-28 w-full" />
        <Skeleton className="h-64 w-full" />
      </div>
    );
  }
  if (ticket.isError) return <Callout variant="danger">{problem(ticket.error)}</Callout>;
  const tk = ticket.data;

  const update = (next: TicketView) => {
    queryClient.setQueryData(key, next);
    void queryClient.invalidateQueries({ queryKey: [...DESK_KEY, "queue"] });
  };
  const staffName = (id: Uuid | null) =>
    !id
      ? t("supportTeam")
      : id === currentUserId
        ? t("you")
        : (names.get(id) ?? (id === tk.assigneeUserId ? tk.assigneeName : null) ?? t("colleague"));

  return (
    <div className="grid gap-6 xl:grid-cols-[minmax(0,1fr)_20rem]">
      <div className="flex min-w-0 flex-col gap-6">
        <section className="flex flex-col gap-3 rounded-lg border border-border bg-surface p-5 shadow-card">
          <div className="flex flex-wrap items-center gap-2">
            <span className="font-mono text-sm text-muted">{tk.reference}</span>
            <TicketStatusBadge status={tk.status} audience="staff" />
            <PriorityBadge priority={tk.priority} />
            <SlaBadge slaDueAt={tk.slaDueAt} firstResponseAt={tk.firstResponseAt} status={tk.status} overdue={tk.overdue} />
            {tk.channel === "CONTACT_FORM" ? <Badge variant="outline">{t("channel.CONTACT_FORM")}</Badge> : null}
          </div>
          <h2 className="font-serif text-xl font-semibold break-words">{tk.subject}</h2>
          <dl className="grid gap-3 text-sm sm:grid-cols-2">
            <div className="flex flex-col gap-0.5">
              <dt className="text-muted">{t("requester")}</dt>
              <dd className="break-all">
                {tk.requesterName ? <span className="font-medium">{tk.requesterName}</span> : null}
                {tk.requesterEmail ? (
                  <a href={`mailto:${tk.requesterEmail}`} className="block text-accent hover:underline">
                    {tk.requesterEmail}
                  </a>
                ) : null}
              </dd>
            </div>
            <div className="flex flex-col gap-0.5">
              <dt className="text-muted">{t("colCategory")}</dt>
              <dd>{categoryLabel(tk.categoryCode)}</dd>
            </div>
            <div className="flex flex-col gap-0.5">
              <dt className="text-muted">{t("colCreated")}</dt>
              <dd>{instant(tk.createdAt)}</dd>
            </div>
            <div className="flex flex-col gap-0.5">
              <dt className="text-muted">{t("slaDue")}</dt>
              <dd>
                {instant(tk.slaDueAt)}
                {tk.firstResponseAt ? <span className="block text-xs text-muted">{t("firstResponse", { at: instant(tk.firstResponseAt) })}</span> : null}
              </dd>
            </div>
          </dl>
        </section>

        <TicketThread
          ticket={tk}
          viewer="staff"
          labels={{
            requester: tk.requesterName || tk.requesterEmail || ts("thread.requester"),
            staff: (m) => staffName(m.authorUserId),
          }}
        />

        <Composer ticket={tk} onUpdated={update} />
      </div>

      <aside className="flex flex-col gap-4" aria-label={t("manageLabel")}>
        <AssignCard ticket={tk} currentUserId={currentUserId} assigneeName={staffName(tk.assigneeUserId)} onUpdated={update} />
        <StatusCard ticket={tk} onUpdated={update} />
      </aside>
    </div>
  );
}

/* ---------------------------------------------------------------- composer: public reply vs internal note */

function Composer({ ticket, onUpdated }: { ticket: TicketView; onUpdated: (t: TicketView) => void }) {
  const t = useTranslations("supportDesk");
  const ts = useTranslations("support");
  const problem = useProblemMessage();
  const bodyId = useId();
  const [mode, setMode] = useState<Mode>("reply");
  const [body, setBody] = useState("");
  const [after, setAfter] = useState<AfterReply>("auto");
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const note = mode === "note";
  const allowed = TICKET_TRANSITIONS[ticket.status];

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!body.trim()) return;
    setPending(true);
    setError(null);
    try {
      const next = await supportDeskApi.message(ticket.id, {
        body: body.trim(),
        internal: note,
        status: note || after === "auto" ? null : after,
      });
      onUpdated(next);
      setBody("");
      setAfter("auto");
      toast.success(note ? t("noteAdded") : t("replySent"));
    } catch (err) {
      setError(problem(err));
    } finally {
      setPending(false);
    }
  };

  return (
    <form
      onSubmit={submit}
      noValidate
      className={cn(
        "flex flex-col gap-4 rounded-lg border-2 p-4 shadow-card transition-colors",
        note ? "border-dashed border-warning/70 bg-warning-soft" : "border-accent/40 bg-surface",
      )}
    >
      <div role="group" aria-label={t("composerMode")} className="grid grid-cols-2 gap-1 rounded-md bg-surface-2 p-1">
        {(["reply", "note"] as const).map((m) => (
          <button
            key={m}
            type="button"
            aria-pressed={mode === m}
            onClick={() => setMode(m)}
            className={cn(
              "flex items-center justify-center gap-2 rounded px-3 py-2 text-sm font-medium transition-colors",
              mode === m ? (m === "note" ? "bg-surface text-fg shadow-card ring-2 ring-warning" : "bg-accent text-accent-fg shadow-card") : "text-muted hover:text-fg",
            )}
          >
            {m === "note" ? <Lock className="size-4" aria-hidden="true" /> : <MessageSquareReply className="size-4" aria-hidden="true" />}
            {m === "note" ? t("modeNote") : t("modeReply")}
          </button>
        ))}
      </div>
      <p className="text-sm" id={`${bodyId}-hint`}>
        {note ? t("noteHint") : t("replyHint", { email: ticket.requesterEmail ?? ts("thread.requester") })}
      </p>
      {error ? <Callout variant="danger">{error}</Callout> : null}
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={bodyId}>{note ? t("noteLabel") : t("replyLabel")}</Label>
        <Textarea
          id={bodyId}
          rows={6}
          maxLength={20000}
          value={body}
          onChange={(e) => setBody(e.target.value)}
          aria-describedby={`${bodyId}-hint`}
          className={note ? "border-warning/60" : undefined}
        />
      </div>
      <div className="flex flex-col gap-3 sm:flex-row sm:items-end sm:justify-between">
        {!note ? (
          <FormField label={t("statusAfterReply")} className="sm:w-64">
            {(p) => (
              <Select<AfterReply>
                {...p}
                value={after}
                onValueChange={setAfter}
                options={[
                  { value: "auto", label: t("statusAfterAuto") },
                  ...allowed.filter((s) => s !== "OPEN").map((s) => ({ value: s, label: ts(`staffStatus.${s}`) })),
                ]}
              />
            )}
          </FormField>
        ) : (
          <span />
        )}
        <Button type="submit" loading={pending} disabled={!body.trim()} variant={note ? "secondary" : "primary"}>
          {note ? <Lock aria-hidden="true" /> : <Send aria-hidden="true" />}
          {note ? t("addNote") : t("sendReply")}
        </Button>
      </div>
    </form>
  );
}

/* ---------------------------------------------------------------- assignment */

function AssignCard({
  ticket,
  currentUserId,
  assigneeName,
  onUpdated,
}: {
  ticket: TicketView;
  currentUserId: Uuid;
  assigneeName: string;
  onUpdated: (t: TicketView) => void;
}) {
  const t = useTranslations("supportDesk");
  const problem = useProblemMessage();
  const [pending, setPending] = useState(false);
  const staff = useSupportStaff();
  const mine = ticket.assigneeUserId === currentUserId;
  const others = (staff.data ?? []).filter((u) => u.id !== currentUserId && u.id !== ticket.assigneeUserId);

  const assign = async (userId: Uuid | null) => {
    setPending(true);
    try {
      onUpdated(await supportDeskApi.assign(ticket.id, userId));
      toast.success(userId ? t("assigned") : t("unassignedDone"));
    } catch (e) {
      toast.error(problem(e));
    } finally {
      setPending(false);
    }
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle className="text-base">{t("assignment")}</CardTitle>
      </CardHeader>
      <CardContent className="flex flex-col gap-3">
        <p className="text-sm">
          <span className="text-muted">{t("currentAssignee")}</span>{" "}
          <span className={ticket.assigneeUserId ? "font-medium" : "text-muted"}>
            {ticket.assigneeUserId ? assigneeName : t("unassigned")}
          </span>
        </p>
        <div className="flex flex-wrap gap-2">
          {!mine ? (
            <Button size="sm" onClick={() => assign(currentUserId)} loading={pending}>
              <UserCheck aria-hidden="true" />
              {t("assignToMe")}
            </Button>
          ) : null}
          {ticket.assigneeUserId ? (
            <Button size="sm" variant="secondary" onClick={() => assign(null)} disabled={pending}>
              <UserMinus aria-hidden="true" />
              {t("unassign")}
            </Button>
          ) : null}
        </div>
        {staff.isError ? (
          <p className="text-xs text-danger">{problem(staff.error)}</p>
        ) : others.length > 0 || staff.isPending ? (
          <FormField label={t("assignToOther")} hint={t("assignToOtherHint")}>
            {(p) => (
              <Combobox
                {...p}
                value={null}
                options={others.map((u) => ({ value: u.id, label: u.displayName }))}
                loading={staff.isPending}
                disabled={pending}
                placeholder={t("searchColleague")}
                onChange={(v) => v && void assign(v)}
              />
            )}
          </FormField>
        ) : (
          <p className="flex items-start gap-2 text-xs leading-5 text-muted">
            <UserPlus className="mt-0.5 size-3.5 shrink-0" aria-hidden="true" />
            {t("noOtherStaff")}
          </p>
        )}
      </CardContent>
    </Card>
  );
}

/* ---------------------------------------------------------------- status and priority */

function StatusCard({ ticket, onUpdated }: { ticket: TicketView; onUpdated: (t: TicketView) => void }) {
  const t = useTranslations("supportDesk");
  const ts = useTranslations("support");
  const problem = useProblemMessage();
  const noteId = useId();
  const [target, setTarget] = useState<TicketStatus | null>(null);
  const [note, setNote] = useState("");
  const [pending, setPending] = useState(false);

  const setPriority = async (p: TicketPriority) => {
    setPending(true);
    try {
      onUpdated(await supportDeskApi.priority(ticket.id, p));
      toast.success(t("priorityChanged"));
    } catch (e) {
      toast.error(problem(e));
    } finally {
      setPending(false);
    }
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle className="text-base">{t("statusAndPriority")}</CardTitle>
      </CardHeader>
      <CardContent className="flex flex-col gap-4">
        <FormField label={t("changeStatus")} hint={t("changeStatusHint")}>
          {(p) => (
            <Select<TicketStatus>
              {...p}
              value={ticket.status}
              onValueChange={(v) => v !== ticket.status && setTarget(v)}
              options={[ticket.status, ...TICKET_TRANSITIONS[ticket.status]].map((s) => ({ value: s, label: ts(`staffStatus.${s}`) }))}
            />
          )}
        </FormField>
        <FormField label={t("priorityLabel")} hint={t("priorityHint")}>
          {(p) => (
            <Select<TicketPriority>
              {...p}
              value={ticket.priority}
              disabled={pending}
              onValueChange={(v) => v !== ticket.priority && void setPriority(v)}
              options={TICKET_PRIORITIES.map((s) => ({ value: s, label: ts(`priority.${s}`) }))}
            />
          )}
        </FormField>
      </CardContent>
      <ConfirmDialog
        open={target !== null}
        onOpenChange={(o) => {
          if (!o) {
            setTarget(null);
            setNote("");
          }
        }}
        title={t("statusDialogTitle")}
        description={target ? t("statusDialogDescription", { status: ts(`staffStatus.${target}`) }) : ""}
        confirmLabel={t("changeStatusConfirm")}
        onConfirm={async () => {
          if (!target) return;
          onUpdated(await supportDeskApi.status(ticket.id, target, note.trim() || null));
          setNote("");
          setTarget(null);
          toast.success(t("statusChanged"));
        }}
      >
        <div className="flex flex-col gap-1.5">
          <Label htmlFor={noteId}>{t("statusNote")}</Label>
          <Textarea id={noteId} rows={3} maxLength={2000} value={note} onChange={(e) => setNote(e.target.value)} aria-describedby={`${noteId}-hint`} />
          <p id={`${noteId}-hint`} className="flex items-center gap-1.5 text-xs text-muted">
            <Lock className="size-3" aria-hidden="true" />
            {t("statusNoteHint")}
          </p>
        </div>
      </ConfirmDialog>
    </Card>
  );
}
