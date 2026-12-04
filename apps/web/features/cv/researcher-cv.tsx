"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { BookOpenText, FilePlus2, Inbox, Plus, UserPlus } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useMemo, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { EmptyState } from "@/components/ui/empty-state";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "@/components/ui/toast";
import { useGroupLabel } from "@/features/forms/labels";
import { groupTypes, useRecordGroups, useRecordTypes } from "@/features/forms/types-query";
import { Link } from "@/i18n/navigation";
import { publicationsApi, recordsApi } from "@/lib/api/endpoints";
import {
  RELATION_KINDS,
  type CvRecord,
  type LegacyAlias,
  type Publication,
  type RecordTypeView,
  type RelationKind,
  type Uuid,
} from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { useProblemMessage } from "@/lib/use-messages";
import { isRetracted, publicationTitle, recordTitle } from "./content";
import { CvProfile } from "./cv-profile";
import { OnBehalfBanner } from "./on-behalf-banner";
import { PublicationCard, RecordCard, type CardActions } from "./record-card";
import { RecordEditorDialog, type EditorState } from "./record-editor";

export interface ResearcherCvProps {
  personId: Uuid | null;
  personName: string;
  /** Set when a manager edits someone else's CV (vekâleten düzenleme). */
  onBehalf?: boolean;
  inboxHref: string;
  /** Join requests page (own CV only). */
  joinRequestsHref?: string | null;
}

type Removing = { kind: "publication"; item: Publication } | { kind: "record"; item: CvRecord } | null;

export function ResearcherCv({ personId, personName, onBehalf = false, inboxHref, joinRequestsHref = null }: ResearcherCvProps) {
  const t = useTranslations("cv");
  if (!personId) {
    return (
      <Callout variant="warning" title={t("noPersonTitle")}>
        {t("noPersonBody")}
      </Callout>
    );
  }
  return (
    <CvBody personId={personId} personName={personName} onBehalf={onBehalf} inboxHref={inboxHref} joinRequestsHref={joinRequestsHref} />
  );
}

/** One entry of the "add record" menu: a record type, or an old rdl-sis category name (katalog §2.2). */
type MenuEntry =
  | { kind: "type"; key: string; type: RecordTypeView }
  | { kind: "alias"; key: string; alias: LegacyAlias; owner: RecordTypeView; choices: RecordTypeView[] };

interface MenuGroup {
  group: string;
  entries: MenuEntry[];
}

/** Menu groups: the types of each group, then the legacy shortcuts placed in that group. */
function menuGroups(groups: { group: string; types: RecordTypeView[] }[], usable: RecordTypeView[]): MenuGroup[] {
  const byCode = new Map(usable.map((x) => [x.code, x]));
  const out: MenuGroup[] = groups.map((g) => ({
    group: g.group,
    entries: g.types.map((type) => ({ kind: "type" as const, key: type.code, type })),
  }));
  for (const owner of usable) {
    for (const alias of owner.sourceMapping?.legacyAliases ?? []) {
      const choices = (alias.chooser ?? []).map((c) => byCode.get(c)).filter((x): x is RecordTypeView => !!x);
      if (alias.chooser && choices.length === 0) continue;
      const target = out.find((g) => g.group === (alias.group ?? owner.groupCode)) ?? out.find((g) => g.group === owner.groupCode);
      target?.entries.push({ kind: "alias", key: `alias:${alias.category}`, alias, owner, choices });
    }
  }
  return out;
}

type CvFilter = "all" | "retracted";

function CvBody({
  personId,
  personName,
  onBehalf,
  inboxHref,
  joinRequestsHref,
}: {
  personId: Uuid;
  personName: string;
  onBehalf: boolean;
  inboxHref: string;
  joinRequestsHref: string | null;
}) {
  const t = useTranslations("cv");
  const locale = useLocale();
  const problem = useProblemMessage();
  const groupLabel = useGroupLabel();
  const queryClient = useQueryClient();
  const types = useRecordTypes();
  const recordGroups = useRecordGroups();
  const pubsKey = ["cv", personId, "publications"] as const;
  const recsKey = ["cv", personId, "records"] as const;
  const pubs = useQuery({ queryKey: pubsKey, queryFn: () => publicationsApi.list(personId) });
  const recs = useQuery({ queryKey: recsKey, queryFn: () => recordsApi.list(personId) });
  const [editor, setEditor] = useState<EditorState>(null);
  const [removing, setRemoving] = useState<Removing>(null);
  const [relating, setRelating] = useState<Publication | null>(null);
  const [choosing, setChoosing] = useState<{ alias: LegacyAlias; choices: RecordTypeView[] } | null>(null);
  const [filter, setFilter] = useState<CvFilter>("all");
  const filterId = useId();

  const usable = useMemo(() => (types.data ?? []).filter((x) => x.active && x.publishedVersion), [types.data]);
  const groups = useMemo(() => groupTypes(usable, recordGroups.data), [usable, recordGroups.data]);
  const menu = useMemo(() => menuGroups(groups, usable), [groups, usable]);
  const pick = (entry: MenuEntry) => {
    if (entry.kind === "type") {
      setEditor({ mode: "create", type: entry.type });
    } else if (entry.alias.chooser) {
      if (entry.choices.length === 1) setEditor({ mode: "create", type: entry.choices[0], preset: entry.alias.preset });
      else setChoosing({ alias: entry.alias, choices: entry.choices });
    } else {
      setEditor({ mode: "create", type: entry.owner, preset: entry.alias.preset, openSection: entry.alias.openSection });
    }
  };
  const typeByCode = useMemo(() => new Map((types.data ?? []).map((x) => [x.code, x])), [types.data]);

  const refresh = async () => {
    await Promise.all([queryClient.invalidateQueries({ queryKey: pubsKey }), queryClient.invalidateQueries({ queryKey: recsKey })]);
  };

  const run = async (fn: () => Promise<unknown>, done: string) => {
    try {
      await fn();
      toast.success(done);
      await refresh();
    } catch (e) {
      toast.error(problem(e));
    }
  };

  const pubActions = (p: Publication): CardActions => {
    const type = typeByCode.get(p.recordTypeCode);
    return {
      onEdit: () => type && setEditor({ mode: "edit", type, id: p.id, version: p.version, data: p.data, provenance: p.provenance }),
      onDelete: () => setRemoving({ kind: "publication", item: p }),
      onVisibility: (v) => run(() => publicationsApi.setVisibility(personId, p.id, v), t("visibilityChanged")),
      onRelate: () => setRelating(p),
      onConfirm: (accept) => run(() => publicationsApi.confirm(personId, p.id, accept), accept ? t("confirmed") : t("declined")),
    };
  };
  const recActions = (r: CvRecord): CardActions => {
    const type = typeByCode.get(r.recordTypeCode);
    return {
      onEdit: () => type && setEditor({ mode: "edit", type, id: r.id, version: r.version, data: r.data }),
      onDelete: () => setRemoving({ kind: "record", item: r }),
      onVisibility: (v) => run(() => recordsApi.setVisibility(personId, r.id, v), t("visibilityChanged")),
    };
  };

  const loading = types.isPending || pubs.isPending || recs.isPending;
  const retractedCount = (pubs.data?.items ?? []).filter(isRetracted).length;
  const error = types.error ?? pubs.error ?? recs.error;
  const total = (pubs.data?.total ?? 0) + (recs.data?.total ?? 0);

  const shared = (() => {
    if (!removing) return false;
    if (removing.kind === "publication") return removing.item.contributors.some((c) => c.personId && c.personId !== personId && c.confirmed);
    return removing.item.participants.some((c) => c.personId && c.personId !== personId && c.confirmed);
  })();
  const removingTitle = removing
    ? removing.kind === "publication"
      ? publicationTitle(removing.item, locale).text
      : recordTitle(removing.item, locale).text
    : "";

  return (
    <div className="flex flex-col gap-6">
      {onBehalf ? <OnBehalfBanner personId={personId} name={personName} /> : null}
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <p className="text-sm text-muted">{loading ? t("loading") : t("summary", { count: total })}</p>
        <div className="flex flex-wrap gap-2">
          <Button asChild variant="secondary">
            <Link href={inboxHref}>
              <Inbox aria-hidden="true" />
              {t("openInbox")}
            </Link>
          </Button>
          {joinRequestsHref ? (
            <Button asChild variant="secondary">
              <Link href={joinRequestsHref}>
                <UserPlus aria-hidden="true" />
                {t("joinRequests")}
              </Link>
            </Button>
          ) : null}
          <AddMenu groups={menu} onPick={pick} />
        </div>
      </div>

      {!loading && (pubs.data?.items.length ?? 0) > 0 ? (
        <div className="flex flex-col gap-1.5 sm:max-w-xs">
          <Label htmlFor={filterId}>{t("filterLabel")}</Label>
          <Select<CvFilter>
            id={filterId}
            value={filter}
            onValueChange={setFilter}
            options={[
              { value: "all", label: t("filterAll") },
              { value: "retracted", label: `${t("filterRetracted")} (${retractedCount})` },
            ]}
          />
        </div>
      ) : null}

      {error ? <Callout variant="danger">{problem(error)}</Callout> : null}

      {loading ? (
        <div className="flex flex-col gap-4" aria-busy="true">
          <Skeleton className="h-40 w-full" />
          <Skeleton className="h-32 w-full" />
        </div>
      ) : groups.length === 0 ? (
        <div className="rounded-lg border border-border bg-surface">
          <EmptyState icon={BookOpenText} title={t("noTypesTitle")} description={t("noTypesBody")} />
        </div>
      ) : filter === "retracted" && retractedCount === 0 ? (
        <p className="rounded-lg border border-border bg-surface px-4 py-6 text-sm text-muted">{t("noRetracted")}</p>
      ) : (
        groups.map((g) => {
          const codes = new Set(g.types.map((x) => x.code));
          const groupPubs = (pubs.data?.items ?? []).filter((p) => codes.has(p.recordTypeCode) && (filter === "all" || isRetracted(p)));
          const groupRecs = filter === "all" ? (recs.data?.items ?? []).filter((r) => codes.has(r.recordTypeCode)) : [];
          const count = groupPubs.length + groupRecs.length;
          if (filter !== "all" && count === 0) return null;
          return (
            <Card key={g.group}>
              <CardHeader className="flex-row flex-wrap items-center justify-between gap-3">
                <CardTitle className="flex items-center gap-2">
                  {groupLabel(g.group)}
                  <Badge variant="outline">{count}</Badge>
                </CardTitle>
                <AddMenu groups={menu.filter((m) => m.group === g.group)} compact onPick={pick} />
              </CardHeader>
              {count === 0 ? (
                <CardContent>
                  <p className="text-sm text-muted">{t("groupEmpty", { group: groupLabel(g.group) })}</p>
                </CardContent>
              ) : (
                <ul className="flex flex-col divide-y divide-border">
                  {groupPubs.map((p) => (
                    <PublicationCard key={p.id} pub={p} personId={personId} allPublications={pubs.data?.items ?? []} actions={pubActions(p)} />
                  ))}
                  {groupRecs.map((r) => (
                    <RecordCard key={r.id} record={r} personId={personId} actions={recActions(r)} />
                  ))}
                </ul>
              )}
            </Card>
          );
        })
      )}

      <section aria-labelledby="cv-profile-title" className="flex flex-col gap-4 pt-2">
        <div className="flex flex-col gap-1 border-b border-border pb-3">
          <h2 id="cv-profile-title" className="font-serif text-xl font-semibold">
            {t("profileSectionTitle")}
          </h2>
          <p className="text-sm text-muted">{t("profileSectionDescription")}</p>
        </div>
        <CvProfile personId={personId} onBehalf={onBehalf} />
      </section>

      <RecordEditorDialog state={editor} owner={{ personId, name: personName }} onClose={() => setEditor(null)} onSaved={refresh} />

      <ConfirmDialog
        open={!!removing}
        onOpenChange={(o) => !o && setRemoving(null)}
        title={shared ? t("unlinkTitle") : t("removeTitle")}
        description={shared ? t("unlinkDescription", { title: removingTitle }) : t("removeDescription", { title: removingTitle })}
        confirmLabel={shared ? t("unlinkConfirm") : t("removeConfirm")}
        destructive
        onConfirm={async () => {
          if (!removing) return;
          if (removing.kind === "publication") await publicationsApi.remove(personId, removing.item.id);
          else await recordsApi.remove(personId, removing.item.id);
          toast.success(shared ? t("unlinked") : t("removed"));
          await refresh();
        }}
      />

      <ChooserDialog
        choosing={choosing}
        onClose={() => setChoosing(null)}
        onChoose={(type) => {
          const alias = choosing?.alias;
          setChoosing(null);
          setEditor({ mode: "create", type, preset: alias?.preset, openSection: alias?.openSection });
        }}
      />

      <RelateDialog
        source={relating}
        candidates={(pubs.data?.items ?? []).filter((p) => p.id !== relating?.id)}
        onClose={() => setRelating(null)}
        onRelate={async (toId, kind) => {
          if (!relating) return;
          await publicationsApi.relate(personId, relating.id, toId, kind);
          toast.success(t("related"));
          await refresh();
        }}
      />
    </div>
  );
}

function AddMenu({
  groups,
  onPick,
  compact = false,
}: {
  groups: MenuGroup[];
  onPick: (entry: MenuEntry) => void;
  compact?: boolean;
}) {
  const t = useTranslations("cv");
  const locale = useLocale();
  const groupLabel = useGroupLabel();
  const all = groups.flatMap((g) => g.entries);
  if (all.length === 0) return null;
  const label = (e: MenuEntry) =>
    e.kind === "type" ? resolveText(e.type.name, locale) || e.type.code : resolveText(e.alias.name, locale) || e.alias.category;
  if (compact && all.length === 1 && all[0].kind === "type") {
    return (
      <Button variant="secondary" size="sm" onClick={() => onPick(all[0])}>
        <Plus aria-hidden="true" />
        {t("addOne", { type: label(all[0]) })}
      </Button>
    );
  }
  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <Button variant={compact ? "secondary" : "primary"} size={compact ? "sm" : "md"}>
          {compact ? <Plus aria-hidden="true" /> : <FilePlus2 aria-hidden="true" />}
          {compact ? t("add") : t("addRecord")}
        </Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent className="max-h-96 overflow-y-auto">
        {groups.map((g) => (
          <div key={g.group} role="group" aria-label={groupLabel(g.group)}>
            {!compact ? <p className="px-2.5 pt-2 pb-1 text-xs font-semibold text-muted uppercase">{groupLabel(g.group)}</p> : null}
            {g.entries.map((entry) => (
              <DropdownMenuItem key={entry.key} onSelect={() => onPick(entry)}>
                {entry.kind === "alias" ? (
                  <span className="flex flex-col">
                    <span>{label(entry)}</span>
                    <span className="text-xs text-muted">
                      {t("aliasHint", { type: resolveText(entry.owner.name, locale) || entry.owner.code })}
                    </span>
                  </span>
                ) : (
                  label(entry)
                )}
              </DropdownMenuItem>
            ))}
          </div>
        ))}
      </DropdownMenuContent>
    </DropdownMenu>
  );
}

/** Legacy shortcut with a chooser (e.g. "Intellectual property"): which record type to open. */
function ChooserDialog({
  choosing,
  onClose,
  onChoose,
}: {
  choosing: { alias: LegacyAlias; choices: RecordTypeView[] } | null;
  onClose: () => void;
  onChoose: (type: RecordTypeView) => void;
}) {
  const t = useTranslations("cv");
  const locale = useLocale();
  const id = useId();
  const [code, setCode] = useState<string | undefined>(undefined);
  const name = choosing ? resolveText(choosing.alias.name, locale) || choosing.alias.category : "";
  const chosen = choosing?.choices.find((c) => c.code === code);
  return (
    <ConfirmDialog
      open={!!choosing}
      onOpenChange={(o) => {
        if (!o) {
          setCode(undefined);
          onClose();
        }
      }}
      title={t("chooserTitle", { name })}
      description={t("chooserDescription")}
      confirmLabel={t("chooserConfirm")}
      confirmDisabled={!chosen}
      onConfirm={async () => {
        if (chosen) onChoose(chosen);
        setCode(undefined);
      }}
    >
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={id} required>
          {t("chooserLabel")}
        </Label>
        <Select<string>
          id={id}
          value={code}
          onValueChange={setCode}
          placeholder={t("chooserLabel")}
          options={(choosing?.choices ?? []).map((c) => ({ value: c.code, label: resolveText(c.name, locale) || c.code }))}
        />
      </div>
    </ConfirmDialog>
  );
}

function RelateDialog({
  source,
  candidates,
  onClose,
  onRelate,
}: {
  source: Publication | null;
  candidates: Publication[];
  onClose: () => void;
  onRelate: (toId: Uuid, kind: RelationKind) => Promise<void>;
}) {
  const t = useTranslations("cv");
  const tr = useTranslations("cv.relationKind");
  const locale = useLocale();
  const kindId = useId();
  const targetId = useId();
  const [kind, setKind] = useState<RelationKind>("VERSION_OF");
  const [target, setTarget] = useState<string | undefined>(undefined);
  return (
    <ConfirmDialog
      open={!!source}
      onOpenChange={(o) => {
        if (!o) {
          setTarget(undefined);
          onClose();
        }
      }}
      title={t("relateTitle")}
      description={source ? t("relateDescription", { title: publicationTitle(source, locale).text }) : ""}
      confirmLabel={t("relate")}
      confirmDisabled={!target}
      onConfirm={async () => {
        if (target) await onRelate(target, kind);
        setTarget(undefined);
      }}
    >
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={kindId} required>
          {t("relationKindLabel")}
        </Label>
        <Select<RelationKind> id={kindId} value={kind} onValueChange={setKind} options={RELATION_KINDS.map((k) => ({ value: k, label: tr(k) }))} />
      </div>
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={targetId} required>
          {t("relationTarget")}
        </Label>
        <Select<string>
          id={targetId}
          value={target}
          onValueChange={setTarget}
          placeholder={t("relationTargetPlaceholder")}
          options={candidates.map((p) => ({ value: p.id, label: publicationTitle(p, locale).text }))}
        />
      </div>
    </ConfirmDialog>
  );
}
