"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { BookOpenText, Check, CheckCheck, Inbox, RotateCcw, UserRound, X } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { EmptyState } from "@/components/ui/empty-state";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { Textarea } from "@/components/ui/input";
import { toast } from "@/components/ui/toast";
import { useRefLabel } from "@/features/reference/ref-options";
import { Link } from "@/i18n/navigation";
import { isApiError } from "@/lib/api/errors";
import { inboxApi } from "@/lib/api/endpoints";
import { REJECT_REASONS, type InboxCandidate, type RejectedMatch, type RejectReason, type Uuid } from "@/lib/api/types";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { cn } from "@/lib/utils";
import { contentLang, contentText } from "./content";
import { HarvestCard } from "./harvest-card";
import { metricsKey, MetricsCards } from "./metrics-cards";
import { OnBehalfBanner } from "./on-behalf-banner";

const REASONS = new Set(["first_sync", "many_new_works", "owner_not_identified", "assessor_shadow", "assessor_off", "daily_cap"]);

export interface PublicationInboxProps {
  personId: Uuid | null;
  personName: string;
  onBehalf?: boolean;
  cvHref: string;
  /** Where the person's identifiers are managed (null when the viewer cannot edit them). */
  identifiersHref: string | null;
}

export function PublicationInbox(props: PublicationInboxProps) {
  const t = useTranslations("cv");
  if (!props.personId) {
    return (
      <Callout variant="warning" title={t("noPersonTitle")}>
        {t("noPersonBody")}
      </Callout>
    );
  }
  return <InboxBody {...props} personId={props.personId} />;
}

function InboxBody({ personId, personName, onBehalf = false, cvHref, identifiersHref }: PublicationInboxProps & { personId: Uuid }) {
  const t = useTranslations("inbox");
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const key = ["cv", personId, "inbox"] as const;
  const rejectedKey = ["cv", personId, "inbox", "rejected"] as const;
  const candidates = useQuery({ queryKey: key, queryFn: () => inboxApi.list(personId) });
  const rejected = useQuery({ queryKey: rejectedKey, queryFn: () => inboxApi.rejected(personId) });
  const [positionFor, setPositionFor] = useState<InboxCandidate | null>(null);
  const [rejecting, setRejecting] = useState<InboxCandidate | null>(null);
  const [approveAllOpen, setApproveAllOpen] = useState(false);
  const [busy, setBusy] = useState<string | null>(null);

  const refresh = async () => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: key }),
      queryClient.invalidateQueries({ queryKey: ["cv", personId, "publications"] }),
    ]);
  };

  const approve = async (c: InboxCandidate, position?: number) => {
    setBusy(c.id);
    try {
      await inboxApi.approve(personId, c.id, position);
      toast.success(t("approved"));
      setPositionFor(null);
      await refresh();
    } catch (e) {
      if (isApiError(e) && e.code === "author_position_required") setPositionFor(c);
      else toast.error(problem(e));
      if (position !== undefined) throw e;
    } finally {
      setBusy(null);
    }
  };

  const list = candidates.data ?? [];
  const flagged = list.filter((c) => c.ownerFlagged).length;

  return (
    <div className="flex flex-col gap-6">
      {onBehalf ? <OnBehalfBanner personId={personId} name={personName} /> : null}
      <HarvestCard
        personId={personId}
        identifiersHref={identifiersHref}
        onFinished={() => {
          void queryClient.invalidateQueries({ queryKey: key });
          void queryClient.invalidateQueries({ queryKey: metricsKey(personId) });
        }}
      />
      <MetricsCards personId={personId} />

      <Card>
        <CardHeader className="sm:flex-row sm:items-start sm:justify-between sm:gap-4">
          <div className="flex flex-col gap-1">
            <CardTitle className="flex items-center gap-2">
              {t("pendingTitle")}
              <Badge variant={list.length ? "accent" : "outline"}>{list.length}</Badge>
            </CardTitle>
            <CardDescription>{t("pendingDescription")}</CardDescription>
          </div>
          <div className="flex flex-wrap gap-2">
            <Button asChild variant="ghost" size="sm">
              <Link href={cvHref}>
                <BookOpenText aria-hidden="true" />
                {t("toCv")}
              </Link>
            </Button>
            <Button variant="secondary" size="sm" disabled={flagged === 0} onClick={() => setApproveAllOpen(true)}>
              <CheckCheck aria-hidden="true" />
              {t("approveAll", { count: flagged })}
            </Button>
          </div>
        </CardHeader>
        {candidates.isError ? (
          <CardContent>
            <Callout variant="danger">{problem(candidates.error)}</Callout>
          </CardContent>
        ) : candidates.isPending ? (
          <CardContent className="flex flex-col gap-3" aria-busy="true">
            <Skeleton className="h-24" />
            <Skeleton className="h-24" />
          </CardContent>
        ) : list.length === 0 ? (
          <EmptyState icon={Inbox} title={t("emptyTitle")} description={t("emptyBody")} />
        ) : (
          <ul className="flex flex-col divide-y divide-border">
            {list.map((c) => (
              <CandidateRow
                key={c.id}
                candidate={c}
                busy={busy === c.id}
                onApprove={() => approve(c)}
                onReject={() => setRejecting(c)}
              />
            ))}
          </ul>
        )}
      </Card>

      <RejectedSection personId={personId} rows={rejected.data ?? []} loading={rejected.isPending} onRestored={() => queryClient.invalidateQueries({ queryKey: rejectedKey })} />

      <PositionDialog candidate={positionFor} onClose={() => setPositionFor(null)} onPick={(pos) => (positionFor ? approve(positionFor, pos) : Promise.resolve())} />
      <RejectDialog
        candidate={rejecting}
        onClose={() => setRejecting(null)}
        onReject={async (reason, note) => {
          if (!rejecting) return;
          await inboxApi.reject(personId, rejecting.id, reason, note);
          toast.success(t("rejected"));
          await Promise.all([refresh(), queryClient.invalidateQueries({ queryKey: rejectedKey })]);
        }}
      />
      <ConfirmDialog
        open={approveAllOpen}
        onOpenChange={setApproveAllOpen}
        title={t("approveAllTitle")}
        description={t("approveAllDescription", { count: flagged })}
        confirmLabel={t("approveAll", { count: flagged })}
        onConfirm={async () => {
          const result = await inboxApi.approveAll(personId);
          toast.success(t("approvedMany", { count: result.approved }));
          await refresh();
        }}
      />
    </div>
  );
}

function CandidateRow({
  candidate: c,
  busy,
  onApprove,
  onReject,
}: {
  candidate: InboxCandidate;
  busy: boolean;
  onApprove: () => void;
  onReject: () => void;
}) {
  const t = useTranslations("inbox");
  const tr = useTranslations("inbox.reason");
  const locale = useLocale();
  const instant = useInstant();
  const typeLabel = useRefLabel("publication_type");
  const p = c.publication;
  const title = contentText(p.title, locale) || t("untitled");
  const authors = p.authors ?? [];
  return (
    <li className="flex flex-col gap-3 px-4 py-4 sm:px-5">
      <div className="flex flex-col gap-1.5">
        <p className={cn("font-serif text-base leading-snug font-semibold", p.retracted && "line-through")} lang={contentLang(p.title, locale)}>
          {title}
        </p>
        {authors.length > 0 ? (
          <p className="text-sm text-muted">
            {authors.slice(0, 12).map((a, i) => (
              <span key={`${a.position ?? i}-${a.name}`} className={cn(a.owner && "font-semibold text-fg")}>
                {a.owner ? <UserRound className="me-0.5 inline size-3.5 text-accent" aria-hidden="true" /> : null}
                {a.name}
                {i < Math.min(authors.length, 12) - 1 ? ", " : ""}
              </span>
            ))}
            {authors.length > 12 ? ` ${t("moreAuthors", { count: authors.length - 12 })}` : ""}
          </p>
        ) : null}
        <p className="text-sm text-muted">
          {[p.venue, p.year].filter(Boolean).join(" · ")}
          {p.doi ? (
            <>
              {" · "}
              <a href={`https://doi.org/${p.doi}`} target="_blank" rel="noreferrer noopener" className="font-mono text-xs text-accent hover:underline">
                {p.doi}
              </a>
            </>
          ) : null}
        </p>
        <div className="flex flex-wrap items-center gap-1.5">
          {p.publicationType ? <Badge variant="outline">{typeLabel(p.publicationType)}</Badge> : null}
          {c.ownerFlagged ? <Badge variant="success">{t("ownerFound")}</Badge> : <Badge variant="warning">{t("ownerNotFound")}</Badge>}
          {c.matchedPublication ? <Badge variant="accent">{t("alreadyInSystem")}</Badge> : null}
          {(c.reasons ?? []).map((r) => (
            <Badge key={r} variant="neutral" title={REASONS.has(r) ? tr(`${r}Hint` as "first_syncHint") : undefined}>
              {REASONS.has(r) ? tr(r as "first_sync") : r}
            </Badge>
          ))}
          <span className="text-xs text-muted">{instant(c.createdAt)}</span>
        </div>
      </div>
      <div className="flex flex-wrap gap-2">
        <Button size="sm" onClick={onApprove} loading={busy}>
          <Check aria-hidden="true" />
          {t("approve")}
        </Button>
        <Button size="sm" variant="secondary" onClick={onReject} disabled={busy}>
          <X aria-hidden="true" />
          {t("reject")}
        </Button>
      </div>
    </li>
  );
}

function PositionDialog({
  candidate,
  onClose,
  onPick,
}: {
  candidate: InboxCandidate | null;
  onClose: () => void;
  onPick: (position: number) => Promise<void>;
}) {
  const t = useTranslations("inbox");
  const id = useId();
  const [position, setPosition] = useState<string | undefined>(undefined);
  const authors = candidate?.publication.authors ?? [];
  return (
    <ConfirmDialog
      open={!!candidate}
      onOpenChange={(o) => {
        if (!o) {
          setPosition(undefined);
          onClose();
        }
      }}
      title={t("positionTitle")}
      description={t("positionDescription")}
      confirmLabel={t("approve")}
      confirmDisabled={!position}
      onConfirm={async () => {
        if (position) await onPick(Number(position));
        setPosition(undefined);
      }}
    >
      <fieldset className="flex flex-col gap-1.5">
        <legend id={`${id}-legend`} className="mb-1 text-sm font-medium">
          {t("positionLegend")}
        </legend>
        <div className="flex max-h-64 flex-col gap-1 overflow-y-auto" role="radiogroup" aria-labelledby={`${id}-legend`}>
          {authors.map((a, i) => {
            const pos = a.position ?? i + 1;
            const rid = `${id}-${pos}`;
            return (
              <label key={rid} htmlFor={rid} className="flex cursor-pointer items-center gap-2 rounded-md px-2 py-1.5 text-sm hover:bg-surface-2">
                <input
                  id={rid}
                  type="radio"
                  name={`${id}-pos`}
                  value={pos}
                  checked={position === String(pos)}
                  onChange={() => setPosition(String(pos))}
                  className="accent-[var(--accent)]"
                />
                <span className="w-6 text-end tabular-nums text-muted">{pos}</span>
                <span>{a.name}</span>
              </label>
            );
          })}
          {authors.length === 0 ? <p className="text-sm text-muted">{t("noAuthors")}</p> : null}
        </div>
      </fieldset>
    </ConfirmDialog>
  );
}

function RejectDialog({
  candidate,
  onClose,
  onReject,
}: {
  candidate: InboxCandidate | null;
  onClose: () => void;
  onReject: (reason: RejectReason, note: string | null) => Promise<void>;
}) {
  const t = useTranslations("inbox");
  const tr = useTranslations("inbox.rejectReason");
  const locale = useLocale();
  const reasonId = useId();
  const noteId = useId();
  const [reason, setReason] = useState<RejectReason>("NOT_MINE");
  const [note, setNote] = useState("");
  return (
    <ConfirmDialog
      open={!!candidate}
      onOpenChange={(o) => {
        if (!o) {
          setNote("");
          setReason("NOT_MINE");
          onClose();
        }
      }}
      title={t("rejectTitle")}
      description={candidate ? t("rejectDescription", { title: contentText(candidate.publication.title, locale) || t("untitled") }) : ""}
      confirmLabel={t("reject")}
      destructive
      confirmDisabled={reason === "OTHER" && !note.trim()}
      onConfirm={async () => {
        await onReject(reason, note.trim() || null);
        setNote("");
      }}
    >
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={reasonId} required>
          {t("rejectReasonLabel")}
        </Label>
        <Select<RejectReason> id={reasonId} value={reason} onValueChange={setReason} options={REJECT_REASONS.map((r) => ({ value: r, label: tr(r) }))} />
      </div>
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={noteId} required={reason === "OTHER"}>
          {t("rejectNote")}
        </Label>
        <Textarea id={noteId} rows={2} value={note} onChange={(e) => setNote(e.target.value)} maxLength={1000} />
        <p className="text-xs text-muted">{t("rejectHint")}</p>
      </div>
    </ConfirmDialog>
  );
}

function RejectedSection({
  personId,
  rows,
  loading,
  onRestored,
}: {
  personId: Uuid;
  rows: RejectedMatch[];
  loading: boolean;
  onRestored: () => Promise<void>;
}) {
  const t = useTranslations("inbox");
  const tr = useTranslations("inbox.rejectReason");
  const instant = useInstant();
  const problem = useProblemMessage();
  const [busy, setBusy] = useState<string | null>(null);
  return (
    <details className="group rounded-lg border border-border bg-surface shadow-card">
      <summary className="flex cursor-pointer items-center justify-between gap-2 px-5 py-4 select-none">
        <span className="font-serif text-lg font-semibold">{t("rejectedTitle")}</span>
        <Badge variant="outline">{loading ? "…" : rows.length}</Badge>
      </summary>
      <div className="border-t border-border">
        {rows.length === 0 ? (
          <p className="px-5 py-4 text-sm text-muted">{t("rejectedEmpty")}</p>
        ) : (
          <ul className="flex flex-col divide-y divide-border">
            {rows.map((r) => (
              <li key={r.id} className="flex flex-col gap-2 px-5 py-3 sm:flex-row sm:items-center sm:justify-between">
                <div className="flex min-w-0 flex-col gap-0.5 text-sm">
                  <span className="font-mono text-xs">{r.doi ?? (r.mawPublicationId ? `MAW #${r.mawPublicationId}` : r.id.slice(0, 8))}</span>
                  <span className="text-muted">
                    {tr(r.reason)}
                    {r.note ? ` · ${r.note}` : ""}
                    {` · ${instant(r.createdAt)}`}
                  </span>
                </div>
                <Button
                  variant="secondary"
                  size="sm"
                  loading={busy === r.id}
                  onClick={async () => {
                    setBusy(r.id);
                    try {
                      await inboxApi.restore(personId, r.id);
                      toast.success(t("restored"));
                      await onRestored();
                    } catch (e) {
                      toast.error(problem(e));
                    } finally {
                      setBusy(null);
                    }
                  }}
                >
                  <RotateCcw aria-hidden="true" />
                  {t("restore")}
                </Button>
              </li>
            ))}
          </ul>
        )}
        <p className="border-t border-border px-5 py-3 text-xs text-muted">{t("restoreHint")}</p>
      </div>
    </details>
  );
}
