"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Check, UserPlus, X } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { EmptyState } from "@/components/ui/empty-state";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "@/components/ui/toast";
import { publicationsApi, recordsApi } from "@/lib/api/endpoints";
import type { JoinRequestStatus, PublicationJoinRequest, RecordJoinRequest, Uuid } from "@/lib/api/types";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { contentLang, contentText, publicationTitle, recordTitle } from "./content";

/** A shared-record slot shown in the position picker. */
interface Slot {
  position: number;
  name: string;
  personId: Uuid | null;
}

/** Common shape of publication and record join requests. */
interface Row {
  id: Uuid;
  kind: "publication" | "record";
  targetId: Uuid | null;
  title: string;
  titleLang?: string;
  personName: string;
  position: number | null;
  status: JoinRequestStatus;
  createdAt: string;
  /** Author / participant list of the target (incoming requests: the record is in the own CV). */
  slots: Slot[];
}

const STATUS_VARIANT = { PENDING: "warning", APPROVED: "success", REJECTED: "neutral" } as const;

/**
 * Join requests (security review H1): requests by others to be added to the person's shared publications and
 * records (approve with an author / participant position, or reject), and the person's own requests.
 */
export function JoinRequests({ personId }: { personId: Uuid }) {
  const t = useTranslations("joinRequests");
  const locale = useLocale();
  const problem = useProblemMessage();
  const pubIn = useQuery({ queryKey: ["join", personId, "pub", "incoming"], queryFn: () => publicationsApi.joinRequests(personId, "incoming") });
  const pubOut = useQuery({ queryKey: ["join", personId, "pub", "outgoing"], queryFn: () => publicationsApi.joinRequests(personId, "outgoing") });
  const recIn = useQuery({ queryKey: ["join", personId, "rec", "incoming"], queryFn: () => recordsApi.joinRequests(personId, "incoming") });
  const recOut = useQuery({ queryKey: ["join", personId, "rec", "outgoing"], queryFn: () => recordsApi.joinRequests(personId, "outgoing") });
  // The own CV supplies titles of records and the author / participant lists for the position picker.
  const pubs = useQuery({ queryKey: ["cv", personId, "publications"], queryFn: () => publicationsApi.list(personId) });
  const recs = useQuery({ queryKey: ["cv", personId, "records"], queryFn: () => recordsApi.list(personId) });

  const untitled = t("untitled");
  const hidden = t("hidden");
  const pubRow = (r: PublicationJoinRequest): Row => {
    const own = pubs.data?.items.find((p) => p.id === r.publicationId);
    const fromRequest = contentText(r.title, locale);
    return {
      id: r.id,
      kind: "publication",
      targetId: r.publicationId,
      title: fromRequest || (own ? publicationTitle(own, locale).text : r.publicationId ? untitled : hidden),
      titleLang: fromRequest ? contentLang(r.title, locale) : own ? publicationTitle(own, locale).lang : undefined,
      personName: r.personName ?? "—",
      position: r.position,
      status: r.status,
      createdAt: r.createdAt,
      slots: (own?.contributors ?? []).map((c) => ({ position: c.position, name: c.name, personId: c.personId })),
    };
  };
  const recRow = (r: RecordJoinRequest): Row => {
    const own = recs.data?.items.find((x) => x.id === r.recordId);
    const title = own ? recordTitle(own, locale) : null;
    return {
      id: r.id,
      kind: "record",
      targetId: r.recordId,
      title: title?.text ?? (r.recordId ? untitled : hidden),
      titleLang: title?.lang,
      personName: r.personName ?? "—",
      position: r.position,
      status: r.status,
      createdAt: r.createdAt,
      slots: (own?.participants ?? []).map((c) => ({ position: c.position, name: c.name, personId: c.personId })),
    };
  };

  const loading = pubIn.isPending || recIn.isPending || pubOut.isPending || recOut.isPending;
  const error = pubIn.error ?? recIn.error ?? pubOut.error ?? recOut.error;
  const incoming = [...(pubIn.data ?? []).map(pubRow), ...(recIn.data ?? []).map(recRow)];
  const outgoing = [...(pubOut.data ?? []).map(pubRow), ...(recOut.data ?? []).map(recRow)].sort((a, b) =>
    b.createdAt.localeCompare(a.createdAt),
  );

  if (loading) {
    return (
      <div className="flex flex-col gap-4" aria-busy="true" aria-label={t("loading")}>
        <Skeleton className="h-32 w-full" />
        <Skeleton className="h-24 w-full" />
      </div>
    );
  }
  return (
    <div className="flex flex-col gap-6">
      {error ? <Callout variant="danger">{problem(error)}</Callout> : null}
      <Card>
        <CardHeader>
          <CardTitle>{t("incomingTitle")}</CardTitle>
        </CardHeader>
        {incoming.length === 0 ? (
          <CardContent>
            <EmptyState icon={UserPlus} title={t("incomingEmpty")} />
          </CardContent>
        ) : (
          <ul className="flex flex-col divide-y divide-border">
            {incoming.map((r) => (
              <IncomingItem key={r.id} row={r} personId={personId} />
            ))}
          </ul>
        )}
      </Card>
      <Card>
        <CardHeader>
          <CardTitle>{t("outgoingTitle")}</CardTitle>
        </CardHeader>
        {outgoing.length === 0 ? (
          <CardContent>
            <p className="text-sm text-muted">{t("outgoingEmpty")}</p>
          </CardContent>
        ) : (
          <ul className="flex flex-col divide-y divide-border">
            {outgoing.map((r) => (
              <OutgoingItem key={r.id} row={r} />
            ))}
          </ul>
        )}
      </Card>
    </div>
  );
}

function Heading({ row }: { row: Row }) {
  const t = useTranslations("joinRequests");
  const instant = useInstant();
  return (
    <div className="flex min-w-0 flex-col gap-1">
      <p className="text-xs font-medium text-muted uppercase">{row.kind === "publication" ? t("publications") : t("records")}</p>
      <p className="font-serif text-base leading-snug font-semibold break-words" lang={row.titleLang}>
        {row.title}
      </p>
      <p className="text-xs text-muted">
        {t("requestedOn", { date: instant(row.createdAt) })}
        {" · "}
        {row.position !== null ? t("requestedPosition", { position: row.position }) : t("noPosition")}
      </p>
    </div>
  );
}

function IncomingItem({ row, personId }: { row: Row; personId: Uuid }) {
  const t = useTranslations("joinRequests");
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const id = useId();
  const free = row.slots.filter((s) => s.personId === null);
  const next = Math.max(0, ...row.slots.map((s) => s.position)) + 1;
  const requested = free.find((s) => s.position === row.position);
  // The default follows the requested slot once the author / participant list has loaded.
  const [picked, setChoice] = useState<string | null>(null);
  const choice = picked ?? (requested ? String(requested.position) : "append");
  const [pending, setPending] = useState(false);
  const [rejecting, setRejecting] = useState(false);
  const isPublication = row.kind === "publication";

  const refresh = () =>
    Promise.all([
      queryClient.invalidateQueries({ queryKey: ["join", personId] }),
      queryClient.invalidateQueries({ queryKey: ["cv", personId] }),
    ]);

  const decide = async (approve: boolean) => {
    // "append": a position past the end makes the server add a new author / participant.
    const position = approve ? (choice === "append" ? next : Number(choice)) : null;
    if (isPublication) await publicationsApi.decideJoin(row.id, approve, position);
    else await recordsApi.decideJoin(row.id, approve, position);
    toast.success(approve ? t("approved") : t("rejected"));
    await refresh();
  };

  const approve = async () => {
    setPending(true);
    try {
      await decide(true);
    } catch (e) {
      toast.error(problem(e));
    } finally {
      setPending(false);
    }
  };

  return (
    <li className="flex flex-col gap-4 px-4 py-4 sm:px-6">
      <div className="flex flex-col gap-2 sm:flex-row sm:items-start sm:justify-between">
        <Heading row={row} />
        <p className="text-sm font-medium sm:max-w-56 sm:text-end">{t("requestedBy", { name: row.personName })}</p>
      </div>
      <div className="flex flex-col gap-3 sm:flex-row sm:items-end sm:justify-between">
        <div className="flex min-w-0 flex-col gap-1.5 sm:w-80">
          <Label htmlFor={id}>{isPublication ? t("authorPosition") : t("participantPosition")}</Label>
          <Select<string>
            id={id}
            value={choice}
            onValueChange={setChoice}
            options={[
              ...free.map((s) => ({ value: String(s.position), label: t("slot", { position: s.position, name: s.name }) })),
              { value: "append", label: isPublication ? t("appendAuthor") : t("appendParticipant") },
            ]}
          />
        </div>
        <div className="flex gap-2">
          <Button variant="secondary" onClick={() => setRejecting(true)} disabled={pending}>
            <X aria-hidden="true" />
            {t("reject")}
          </Button>
          <Button onClick={approve} loading={pending}>
            <Check aria-hidden="true" />
            {t("approve")}
          </Button>
        </div>
      </div>
      <ConfirmDialog
        open={rejecting}
        onOpenChange={setRejecting}
        title={t("rejectTitle")}
        description={t("rejectDescription", { name: row.personName, title: row.title })}
        confirmLabel={t("reject")}
        destructive
        onConfirm={() => decide(false)}
      />
    </li>
  );
}

function OutgoingItem({ row }: { row: Row }) {
  const t = useTranslations("joinRequests.status");
  return (
    <li className="flex flex-col gap-2 px-4 py-4 sm:flex-row sm:items-start sm:justify-between sm:px-6">
      <Heading row={row} />
      <Badge variant={STATUS_VARIANT[row.status]} className="self-start">
        {t(row.status)}
      </Badge>
    </li>
  );
}
