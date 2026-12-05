"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { BookOpenText, ChevronRight, FilePlus2, Inbox, Plus, Search, UserPlus } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useSearchParams } from "next/navigation";
import { useId, useMemo, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardHeader, CardTitle } from "@/components/ui/card";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { EmptyState } from "@/components/ui/empty-state";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { PageHeader } from "@/components/ui/page-header";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "@/components/ui/toast";
import { useGroupLabel } from "@/features/forms/labels";
import { groupTypes, useRecordGroups, useRecordTypes } from "@/features/forms/types-query";
import { Link, usePathname, useRouter } from "@/i18n/navigation";
import { publicationsApi, recordsApi } from "@/lib/api/endpoints";
import {
  RELATION_KINDS,
  type CvRecord,
  type Publication,
  type RecordTypeView,
  type RelationKind,
  type Uuid,
} from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { useHydrated } from "@/lib/use-hydrated";
import { useProblemMessage } from "@/lib/use-messages";
import { isRetracted, publicationTitle, recordTitle } from "./content";
import { cvTypeHref } from "./cv-paths";
import { CvPhotoCard } from "./cv-photo";
import { CvProfile } from "./cv-profile";
import { OnBehalfBanner } from "./on-behalf-banner";
import { PublicationCard, RecordCard, type CardActions } from "./record-card";
import { RecordEditorPanel, type EditorState } from "./record-editor";

export interface ResearcherCvProps {
  personId: Uuid | null;
  personName: string;
  /** Set when a manager edits someone else's CV (vekâleten düzenleme). */
  onBehalf?: boolean;
  inboxHref: string;
  /** Join requests page (own CV only). */
  joinRequestsHref?: string | null;
  /** CV root (overview); each record type has its own page under `<cvHref>/type/<code>`. */
  cvHref: string;
  /** Show only this record type (one page per type, as rdl-sis's sidebar categories); null = overview. */
  typeCode?: string | null;
}

type Removing = { kind: "publication"; item: Publication } | { kind: "record"; item: CvRecord } | null;

export function ResearcherCv({
  personId,
  personName,
  onBehalf = false,
  inboxHref,
  joinRequestsHref = null,
  cvHref,
  typeCode = null,
}: ResearcherCvProps) {
  const t = useTranslations("cv");
  if (!personId) {
    return (
      <Callout variant="warning" title={t("noPersonTitle")}>
        {t("noPersonBody")}
      </Callout>
    );
  }
  return (
    <CvBody
      personId={personId}
      personName={personName}
      onBehalf={onBehalf}
      inboxHref={inboxHref}
      joinRequestsHref={joinRequestsHref}
      cvHref={cvHref}
      typeCode={typeCode}
    />
  );
}

/** One entry of the "add record" menu. Old rdl-sis category names are not listed (they only duplicated types). */
type MenuEntry = { kind: "type"; key: string; type: RecordTypeView };

interface MenuGroup {
  group: string;
  entries: MenuEntry[];
}

/** Menu groups: the record types of each group. */
function menuGroups(groups: { group: string; types: RecordTypeView[] }[]): MenuGroup[] {
  return groups.map((g) => ({
    group: g.group,
    entries: g.types.map((type) => ({ kind: "type" as const, key: type.code, type })),
  }));
}

type CvFilter = "all" | "retracted";

function CvBody({
  personId,
  personName,
  onBehalf,
  inboxHref,
  joinRequestsHref,
  cvHref,
  typeCode,
}: {
  personId: Uuid;
  personName: string;
  onBehalf: boolean;
  inboxHref: string;
  joinRequestsHref: string | null;
  cvHref: string;
  typeCode: string | null;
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
  const router = useRouter();
  const pathname = usePathname();
  const searchParams = useSearchParams();
  const [removing, setRemoving] = useState<Removing>(null);
  const [relating, setRelating] = useState<Publication | null>(null);
  const [filter, setFilter] = useState<CvFilter>("all");
  const [search, setSearch] = useState("");
  const filterId = useId();
  const searchId = useId();

  // Shared query data is read only after hydration (see useHydrated): the sidebar may have fetched it already.
  const hydrated = useHydrated();
  const typeList = hydrated ? types.data : undefined;
  const usable = useMemo(() => (typeList ?? []).filter((x) => x.active && x.publishedVersion), [typeList]);
  const groups = useMemo(() => groupTypes(usable, recordGroups.data), [usable, recordGroups.data]);
  const menu = useMemo(() => menuGroups(groups), [groups]);
  /** The editor opens in the page of the record type: `?new=1` or `?edit=<id>`. */
  const openNew = (type: RecordTypeView) => router.push(cvTypeHref(cvHref, type.code) + "?new=1");
  const pick = (entry: MenuEntry) => openNew(entry.type);
  const typeByCode = useMemo(() => new Map((typeList ?? []).map((x) => [x.code, x])), [typeList]);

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
      onEdit: () => type && router.push(`${cvTypeHref(cvHref, type.code)}?edit=${encodeURIComponent(p.id)}`),
      onDelete: () => setRemoving({ kind: "publication", item: p }),
      onVisibility: (v) => run(() => publicationsApi.setVisibility(personId, p.id, v), t("visibilityChanged")),
      onRelate: () => setRelating(p),
      onConfirm: (accept) => run(() => publicationsApi.confirm(personId, p.id, accept), accept ? t("confirmed") : t("declined")),
    };
  };
  const recActions = (r: CvRecord): CardActions => {
    const type = typeByCode.get(r.recordTypeCode);
    return {
      onEdit: () => type && router.push(`${cvTypeHref(cvHref, type.code)}?edit=${encodeURIComponent(r.id)}`),
      onDelete: () => setRemoving({ kind: "record", item: r }),
      onVisibility: (v) => run(() => recordsApi.setVisibility(personId, r.id, v), t("visibilityChanged")),
    };
  };

  const loading = !hydrated || types.isPending || pubs.isPending || recs.isPending;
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

  const allPubs = pubs.data?.items ?? [];
  const allRecs = recs.data?.items ?? [];
  const countOf = (code: string) =>
    allPubs.filter((p) => p.recordTypeCode === code).length + allRecs.filter((r) => r.recordTypeCode === code).length;
  const typeName = (type: RecordTypeView) => resolveText(type.name, locale) || type.code;

  const inboxButton = (
    <Button asChild variant="secondary">
      <Link href={inboxHref}>
        <Inbox aria-hidden="true" />
        {t("openInbox")}
      </Link>
    </Button>
  );
  const joinButton = joinRequestsHref ? (
    <Button asChild variant="secondary">
      <Link href={joinRequestsHref}>
        <UserPlus aria-hidden="true" />
        {t("joinRequests")}
      </Link>
    </Button>
  ) : null;

  const renderOverview = () => (
    <>
      <div className="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between">
        <p className="max-w-2xl text-sm leading-6 text-muted">
          {loading ? t("loading") : t("summary", { count: total })}
          {onBehalf && !loading && groups.length > 0 ? ` ${t("overviewHint")}` : null}
        </p>
        <div className="flex shrink-0 flex-wrap gap-2">
          {inboxButton}
          {joinButton}
          {loading ? null : <AddMenu groups={menu} onPick={pick} />}
        </div>
      </div>

      {error ? <Callout variant="danger">{problem(error)}</Callout> : null}

      {/* the signed-in researcher reaches every record type from the sidebar tree; the type grid is for an admin
          editing someone else's CV, whose sidebar has no such tree */}
      {loading ? (
        onBehalf ? (
          <div className="grid items-start gap-4 lg:grid-cols-2" aria-busy="true">
            <Skeleton className="h-64 w-full" />
            <Skeleton className="h-40 w-full" />
          </div>
        ) : null
      ) : groups.length === 0 ? (
        <div className="rounded-lg border border-border bg-surface">
          <EmptyState icon={BookOpenText} title={t("noTypesTitle")} description={t("noTypesBody")} />
        </div>
      ) : !onBehalf ? null : (
        // Masonry columns: groups differ a lot in length (21 publication types vs 1), so a grid would leave holes.
        <div className="gap-4 lg:columns-2">
          {groups.map((g) => {
            const count = g.types.reduce((n, x) => n + countOf(x.code), 0);
            return (
              <Card key={g.group} className="mb-4 break-inside-avoid">
                <CardHeader className="flex-row items-center justify-between gap-3">
                  <CardTitle>{groupLabel(g.group)}</CardTitle>
                  <Badge variant={count > 0 ? "accent" : "outline"} className="tabular-nums">
                    {count}
                  </Badge>
                </CardHeader>
                <ul className="flex flex-col p-2 sm:px-3">
                  {g.types.map((type) => {
                    const n = countOf(type.code);
                    return (
                      <li key={type.code}>
                        <Link
                          href={cvTypeHref(cvHref, type.code)}
                          className="group flex items-center gap-3 rounded-md px-3 py-2 text-sm transition-colors hover:bg-surface-2"
                        >
                          <span className={n > 0 ? "min-w-0 flex-1 font-medium text-fg" : "min-w-0 flex-1 text-fg/80"}>{typeName(type)}</span>
                          <span className={n > 0 ? "text-sm font-medium text-accent tabular-nums" : "text-sm text-muted tabular-nums"}>{n}</span>
                          <ChevronRight className="size-4 shrink-0 text-muted transition-transform group-hover:translate-x-0.5 rtl:rotate-180" aria-hidden="true" />
                        </Link>
                      </li>
                    );
                  })}
                </ul>
              </Card>
            );
          })}
        </div>
      )}

      <section aria-labelledby="cv-profile-title" className="flex flex-col gap-4 pt-2">
        <div className="flex flex-col gap-1 border-b border-border pb-3">
          <h2 id="cv-profile-title" className="font-serif text-xl font-semibold">
            {t("profileSectionTitle")}
          </h2>
          <p className="text-sm text-muted">{t("profileSectionDescription")}</p>
        </div>
        <CvPhotoCard personId={personId} personName={personName} onBehalf={onBehalf} />
        <CvProfile personId={personId} onBehalf={onBehalf} />
      </section>
    </>
  );

  const editId = searchParams.get("edit");
  const creating = searchParams.has("new");
  const editorFor = (type: RecordTypeView | undefined, typePubs: Publication[], typeRecs: CvRecord[]): EditorState => {
    if (!type) return null;
    if (creating && usable.some((x) => x.code === type.code)) return { mode: "create", type };
    if (editId) {
      const p = typePubs.find((x) => x.id === editId);
      if (p) return { mode: "edit", type, id: p.id, version: p.version, data: p.data, provenance: p.provenance };
      const r = typeRecs.find((x) => x.id === editId);
      if (r) return { mode: "edit", type, id: r.id, version: r.version, data: r.data };
    }
    return null;
  };

  const renderType = (code: string) => {
    const type = typeByCode.get(code);
    if (!loading && !type) {
      return (
        <Callout variant="warning" title={t("typeNotFoundTitle")}>
          <p>{t("typeNotFoundBody")}</p>
          <Link href={cvHref} className="mt-2 inline-block font-medium text-accent underline-offset-4 hover:underline">
            {t("backToCv")}
          </Link>
        </Callout>
      );
    }
    const typePubs = allPubs.filter((p) => p.recordTypeCode === code);
    const typeRecs = allRecs.filter((r) => r.recordTypeCode === code);
    const editor = editorFor(type, typePubs, typeRecs);
    const retracted = typePubs.filter(isRetracted).length;
    const needle = search.trim().toLocaleLowerCase(locale);
    const matches = (title: string) => !needle || title.toLocaleLowerCase(locale).includes(needle);
    const shownPubs = typePubs.filter((p) => (filter === "all" || isRetracted(p)) && matches(publicationTitle(p, locale).text));
    const shownRecs = filter === "all" ? typeRecs.filter((r) => matches(recordTitle(r, locale).text)) : [];
    const count = typePubs.length + typeRecs.length;
    const entries = menu
      .flatMap((m) => m.entries)
      .filter((e) => e.type.code === code);
    const addAction =
      loading || entries.length === 0 ? null : entries.length === 1 ? (
        <Button onClick={() => pick(entries[0])}>
          <FilePlus2 aria-hidden="true" />
          {t("addRecord")}
        </Button>
      ) : (
        <AddMenu groups={[{ group: type?.groupCode ?? "", entries }]} onPick={pick} />
      );
    return (
      <>
        <PageHeader
          eyebrow={
            <span className="flex flex-wrap items-center gap-1.5">
              <Link href={cvHref} className="underline-offset-4 hover:underline">
                {t("title")}
              </Link>
              {type ? (
                <>
                  <ChevronRight className="size-3" aria-hidden="true" />
                  <span>{groupLabel(type.groupCode)}</span>
                </>
              ) : null}
            </span>
          }
          title={type ? typeName(type) : <Skeleton className="h-8 w-64" />}
          description={type ? resolveText(type.description, locale) || undefined : undefined}
          actions={
            editor ? null : (
              <>
                {type?.coreKind === "PUBLICATION" ? inboxButton : null}
                {joinButton}
                {addAction}
              </>
            )
          }
        />

        {error ? <Callout variant="danger">{problem(error)}</Callout> : null}

        {editor ? (
          <RecordEditorPanel
            state={editor}
            owner={{ personId, name: personName }}
            onClose={() => router.replace(pathname)}
            onSaved={refresh}
          />
        ) : loading ? (
          <div className="flex flex-col gap-4" aria-busy="true">
            <Skeleton className="h-10 w-full sm:max-w-sm" />
            <Skeleton className="h-40 w-full" />
          </div>
        ) : count === 0 ? (
          <div className="rounded-lg border border-border bg-surface">
            <EmptyState
              icon={BookOpenText}
              title={t("typeEmptyTitle")}
              description={t("typeEmptyBody", { type: type ? typeName(type) : code })}
              action={addAction}
            />
          </div>
        ) : (
          <>
            <div className="flex flex-col gap-3 sm:flex-row sm:items-end sm:justify-between">
              <div className="flex flex-col gap-3 sm:flex-row sm:items-end">
                <div className="flex flex-col gap-1.5 sm:w-80">
                  <Label htmlFor={searchId}>{t("searchLabel")}</Label>
                  <div className="relative">
                    <Search className="pointer-events-none absolute start-3 top-1/2 size-4 -translate-y-1/2 text-muted" aria-hidden="true" />
                    <Input
                      id={searchId}
                      type="search"
                      value={search}
                      onChange={(e) => setSearch(e.target.value)}
                      placeholder={t("searchPlaceholder")}
                      className="ps-9"
                    />
                  </div>
                </div>
                {typePubs.length > 0 ? (
                  <div className="flex flex-col gap-1.5 sm:w-64">
                    <Label htmlFor={filterId}>{t("filterLabel")}</Label>
                    <Select<CvFilter>
                      id={filterId}
                      value={filter}
                      onValueChange={setFilter}
                      options={[
                        { value: "all", label: t("filterAll") },
                        { value: "retracted", label: `${t("filterRetracted")} (${retracted})` },
                      ]}
                    />
                  </div>
                ) : null}
              </div>
              <p className="text-sm text-muted" aria-live="polite">
                {t("typeSummary", { shown: shownPubs.length + shownRecs.length, count })}
              </p>
            </div>
            {filter === "retracted" && retracted === 0 ? (
              <p className="rounded-lg border border-border bg-surface px-4 py-6 text-sm text-muted">{t("noRetracted")}</p>
            ) : shownPubs.length + shownRecs.length === 0 ? (
              <p className="rounded-lg border border-border bg-surface px-4 py-6 text-sm text-muted">{t("noMatches")}</p>
            ) : (
              <Card>
                <ul className="flex flex-col divide-y divide-border">
                  {shownPubs.map((p) => (
                    <PublicationCard key={p.id} pub={p} personId={personId} allPublications={allPubs} actions={pubActions(p)} />
                  ))}
                  {shownRecs.map((r) => (
                    <RecordCard key={r.id} record={r} personId={personId} actions={recActions(r)} />
                  ))}
                </ul>
              </Card>
            )}
          </>
        )}
      </>
    );
  };

  return (
    <div className="flex flex-col gap-6">
      {onBehalf ? <OnBehalfBanner personId={personId} name={personName} /> : null}
      {typeCode ? renderType(typeCode) : renderOverview()}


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
  const label = (e: MenuEntry) => resolveText(e.type.name, locale) || e.type.code;
  if (compact && all.length === 1) {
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
                {label(entry)}
              </DropdownMenuItem>
            ))}
          </div>
        ))}
      </DropdownMenuContent>
    </DropdownMenu>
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
