"use client";

import { keepPreviousData, useQuery, useQueryClient } from "@tanstack/react-query";
import { Check, ClipboardCheck, RefreshCw, Undo2, X } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { EmptyState } from "@/components/ui/empty-state";
import { Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { Link } from "@/i18n/navigation";
import { opsApi } from "@/lib/api/endpoints";
import { OPS_JOB_STATES, type OpsJob } from "@/lib/api/system-types";
import { useInstant } from "@/lib/use-format";
import { ActionDialog, ErrorExplanation, JobStateBadge, OPS_KEY, useDuration, useNow, useOperationLabel, useOperationPhase, useSecretLabel } from "./shared";

const SIZE = 20;
const NOTE_MAX = 1000;

/** Four-eyes approvals (K30): pending and decided requests, approve / reject with a note, withdraw own requests. */
export function SystemApprovals({ meId }: { meId: string }) {
  const t = useTranslations("system.approvals");
  return (
    <Tabs defaultValue="pending">
      <TabsList>
        <TabsTrigger value="pending">{t("tabPending")}</TabsTrigger>
        <TabsTrigger value="history">{t("tabHistory")}</TabsTrigger>
      </TabsList>
      <TabsContent value="pending">
        <ApprovalList meId={meId} pending />
      </TabsContent>
      <TabsContent value="history">
        <ApprovalList meId={meId} pending={false} />
      </TabsContent>
    </Tabs>
  );
}

function ApprovalList({ meId, pending }: { meId: string; pending: boolean }) {
  const t = useTranslations("system.approvals");
  const tj = useTranslations("system.jobs");
  const ts = useTranslations("system.states");
  const tc = useTranslations("system.common");
  const tu = useTranslations("ui");
  const filterId = useId();
  const [state, setState] = useState("all");
  const [page, setPage] = useState(0);
  const query = useQuery({
    queryKey: [...OPS_KEY, "approvals", { pending, state, page }],
    queryFn: () => opsApi.approvals(pending ? "PENDING_APPROVAL" : state === "all" ? undefined : state, page, SIZE),
    placeholderData: keepPreviousData,
    refetchInterval: 20_000,
  });
  const data = query.data;
  const pages = data ? Math.max(1, Math.ceil(data.total / SIZE)) : 1;

  return (
    <div className="flex flex-col gap-4">
      {data && !data.policy.fourEyes ? <Callout variant="warning">{t("fourEyesOff")}</Callout> : null}
      <div className="flex flex-wrap items-end justify-between gap-3">
        {!pending ? (
          <div className="flex w-full max-w-xs flex-col gap-1.5">
            <Label htmlFor={filterId}>{tj("filterState")}</Label>
            <Select
              id={filterId}
              value={state}
              onValueChange={(v) => {
                setState(v);
                setPage(0);
              }}
              options={[
                { value: "all", label: tj("all") },
                ...OPS_JOB_STATES.map((s) => ({ value: s, label: ts(s) })),
              ]}
            />
          </div>
        ) : (
          <span />
        )}
        <Button variant="secondary" size="sm" onClick={() => void query.refetch()} loading={query.isFetching}>
          <RefreshCw aria-hidden="true" />
          {tc("refresh")}
        </Button>
      </div>
      {query.isPending ? (
        <Skeleton className="h-40" />
      ) : query.isError ? (
        <ErrorExplanation error={query.error} />
      ) : data!.items.length === 0 ? (
        <div className="rounded-lg border border-border bg-surface">
          <EmptyState
            icon={ClipboardCheck}
            title={pending ? t("empty") : t("historyEmpty")}
            description={pending ? t("emptyBody") : undefined}
          />
        </div>
      ) : (
        <ul className="flex flex-col gap-4" aria-label={t("caption")}>
          {data!.items.map((r) => (
            <li key={r.id}>
              <RequestCard r={r} mine={r.requestedBy === meId} onChanged={() => void query.refetch()} />
            </li>
          ))}
        </ul>
      )}
      {data && data.total > SIZE ? (
        <nav aria-label={tu("paginationLabel")} className="flex items-center justify-between gap-3 text-sm">
          <Button variant="secondary" size="sm" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>
            {tu("previousPage")}
          </Button>
          <span className="text-muted">{tu("pageOf", { page: page + 1, pages })}</span>
          <Button variant="secondary" size="sm" disabled={page + 1 >= pages} onClick={() => setPage((p) => p + 1)}>
            {tu("nextPage")}
          </Button>
        </nav>
      ) : null}
    </div>
  );
}

function RequestCard({ r, mine, onChanged }: { r: OpsJob; mine: boolean; onChanged: () => void }) {
  const t = useTranslations("system.approvals");
  const tc = useTranslations("system.common");
  const tj = useTranslations("system.job");
  const op = useOperationLabel();
  const secretLabel = useSecretLabel();
  const instant = useInstant();
  const duration = useDuration();
  const now = useNow(30_000);
  const phaseOf = useOperationPhase();
  const qc = useQueryClient();
  const [decision, setDecision] = useState<"APPROVE" | "REJECT" | null>(null);
  const [withdraw, setWithdraw] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const pending = r.state === "PENDING_APPROVAL";
  const left = r.expiresAt ? (Date.parse(r.expiresAt) - now) / 1000 : null;
  const params = r.params ?? {};

  const changed = async () => {
    onChanged();
    await qc.invalidateQueries({ queryKey: OPS_KEY });
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex flex-wrap items-center gap-2 text-lg">
          {op(r.type, r.params)}
          <JobStateBadge state={r.state} />
        </CardTitle>
        <p className="text-sm text-muted">{t("requested", { name: r.requestedByName ?? "–", time: instant(r.requestedAt) })}</p>
      </CardHeader>
      <CardContent className="flex flex-col gap-3 text-sm">
        <ul className="flex flex-col gap-0.5">
          {typeof params.backup === "string" ? <li className="font-mono text-xs">{t("paramBackup", { backup: params.backup })}</li> : null}
          {typeof params.targetTime === "string" ? <li>{t("paramTarget", { time: instant(params.targetTime) })}</li> : null}
          {typeof params.secret === "string" ? <li>{t("paramSecret", { secret: secretLabel(params.secret) })}</li> : null}
          {typeof params.toVersion === "string" ? <li>{t("paramToVersion", { version: params.toVersion })}</li> : null}
        </ul>
        {r.type === "migration.export" ? <Callout variant="warning">{t("migrationExportNote")}</Callout> : null}
        {r.reason ? (
          <div>
            <p className="font-medium">{t("reason")}</p>
            <p className="whitespace-pre-wrap text-muted">{r.reason}</p>
          </div>
        ) : null}
        {pending && left !== null ? (
          <p className={left <= 3600 ? "font-medium text-warning" : "text-muted"}>
            {left > 0 ? t("expiresIn", { duration: duration(left) }) : t("expired")}
            {r.expiresAt ? ` (${t("expiresAt", { time: instant(r.expiresAt) })})` : null}
          </p>
        ) : null}
        {!pending && r.decidedByName ? (
          <p className="text-muted">{t("decided", { name: r.decidedByName, time: instant(r.decidedAt) })}</p>
        ) : null}
        {r.decisionNote ? <p className="whitespace-pre-wrap">{r.decisionNote}</p> : null}
        {r.errorCode && !pending ? <ErrorExplanation error={r.errorCode} detail={r.errorDetail} phase={phaseOf(r.type)} variant="warning" /> : null}
        {pending && mine ? (
          <Callout variant="info">{t("ownRequest")}</Callout>
        ) : null}
        {error ? <ErrorExplanation error={error} /> : null}
        <div className="flex flex-wrap gap-2 pt-1">
          {pending && !mine ? (
            <>
              <Button size="sm" onClick={() => setDecision("APPROVE")}>
                <Check aria-hidden="true" />
                {t("approve")}
              </Button>
              <Button size="sm" variant="secondary" onClick={() => setDecision("REJECT")}>
                <X aria-hidden="true" />
                {t("reject")}
              </Button>
            </>
          ) : null}
          {pending ? (
            <Button size="sm" variant="ghost" onClick={() => setWithdraw(true)}>
              <Undo2 aria-hidden="true" />
              {t("withdraw")}
            </Button>
          ) : null}
          <Button asChild size="sm" variant="ghost">
            <Link href={`/panel/admin/system/jobs/${r.id}`}>{tc("viewJob")}</Link>
          </Button>
        </div>
      </CardContent>
      {decision ? (
        <DecisionDialog
          r={r}
          decision={decision}
          onClose={() => setDecision(null)}
          onDone={async () => {
            setError(null);
            await changed();
          }}
        />
      ) : null}
      <ActionDialog
        open={withdraw}
        onOpenChange={setWithdraw}
        title={tj("withdrawTitle")}
        description={tj("withdrawDescription")}
        reason="required"
        destructive
        confirmLabel={t("withdraw")}
        onConfirm={async (reason) => {
          await opsApi.cancel(r.id, reason ?? "");
          await changed();
        }}
      />
    </Card>
  );
}

function DecisionDialog({
  r,
  decision,
  onClose,
  onDone,
}: {
  r: OpsJob;
  decision: "APPROVE" | "REJECT";
  onClose: () => void;
  onDone: () => Promise<void>;
}) {
  const t = useTranslations("system.approvals");
  const op = useOperationLabel();
  const noteId = useId();
  const [note, setNote] = useState("");
  const tooLong = note.trim().length > NOTE_MAX;
  const approve = decision === "APPROVE";
  return (
    <ActionDialog
      open
      onOpenChange={(o) => {
        if (!o) onClose();
      }}
      title={approve ? t("approveTitle") : t("rejectTitle")}
      description={approve ? t("approveDescription", { operation: op(r.type, r.params) }) : t("rejectDescription")}
      reason="none"
      destructive={approve}
      confirmLabel={approve ? t("approve") : t("reject")}
      confirmDisabled={tooLong}
      onConfirm={async () => {
        await opsApi.decide(r.id, decision, note.trim() || null);
        await onDone();
      }}
    >
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={noteId}>{t("noteLabel")}</Label>
        <Textarea
          id={noteId}
          value={note}
          onChange={(e) => setNote(e.target.value)}
          rows={3}
          aria-invalid={tooLong || undefined}
          aria-describedby={`${noteId}-hint`}
        />
        <p id={`${noteId}-hint`} className={tooLong ? "text-xs font-medium text-danger" : "text-xs text-muted"}>
          {tooLong ? t("noteTooLong") : t("noteHint")}
        </p>
      </div>
    </ActionDialog>
  );
}
