"use client";

import { useQueryClient } from "@tanstack/react-query";
import {
  Ban,
  ChevronRight,
  FolderTree,
  Merge,
  MoreHorizontal,
  MoveRight,
  Network,
  Pencil,
  Plus,
  Search,
} from "lucide-react";
import { useFormatter, useLocale, useTranslations } from "next-intl";
import { useEffect, useId, useMemo, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Dialog, DialogContent, DialogFooter } from "@/components/ui/dialog";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { EmptyState } from "@/components/ui/empty-state";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Skeleton } from "@/components/ui/skeleton";
import { Switch } from "@/components/ui/switch";
import { toast } from "@/components/ui/toast";
import { useRefLabel } from "@/features/reference/ref-options";
import { orgApi } from "@/lib/api/endpoints";
import { isApiError } from "@/lib/api/errors";
import type { LocaleCode, OrgUnit } from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { useLocalDate } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { cn, todayIso } from "@/lib/utils";
import { UnitFormDialog, type UnitDialogState } from "./unit-form-dialog";
import { UnitPicker } from "./unit-picker";
import { buildTree, isActiveUnit, subtreeIds, UNITS_KEY, useUnits, type UnitNode } from "./units";

type Pending =
  | { kind: "move"; unit: OrgUnit }
  | { kind: "deactivate"; unit: OrgUnit }
  | { kind: "merge"; unit: OrgUnit; target?: string | null }
  | null;

/** 409 duplicate_unit from a move or merge: the name is taken under the (new) parent (U1). */
interface DuplicateHit {
  kind: "move" | "merge";
  unit: OrgUnit;
  existingId: string | null;
}

function duplicateOf(e: unknown): { existingId: string | null } | null {
  if (!isApiError(e) || e.code !== "duplicate_unit") return null;
  return { existingId: typeof e.body.existingId === "string" ? e.body.existingId : null };
}

function fold(s: string) {
  return s.toLocaleLowerCase().normalize("NFD").replace(/\p{Diacritic}/gu, "");
}

export function UnitsAdmin({ requiredLocales }: { requiredLocales: readonly LocaleCode[] }) {
  const t = useTranslations("org");
  const locale = useLocale();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const units = useUnits();
  const typeLabel = useRefLabel("unit_type");
  const localDate = useLocalDate();
  const searchId = useId();
  const inactiveId = useId();
  const [search, setSearch] = useState("");
  const [showInactive, setShowInactive] = useState(false);
  const [collapsed, setCollapsed] = useState<Set<string>>(new Set());
  const [dialog, setDialog] = useState<UnitDialogState>(null);
  const [pending, setPending] = useState<Pending>(null);
  const [duplicate, setDuplicate] = useState<DuplicateHit | null>(null);
  const [focusId, setFocusId] = useState<string | null>(null);

  const today = todayIso();
  const tree = useMemo(() => buildTree(units.data ?? [], locale), [units.data, locale]);
  const query = fold(search.trim());

  /** A node is shown if it (or a descendant) matches the search and the activity filter. */
  const visible = useMemo(() => {
    const keep = new Set<string>();
    const walk = (n: UnitNode): boolean => {
      const childMatch = n.children.map(walk).some(Boolean);
      const u = n.unit;
      const active = isActiveUnit(u, today);
      const text = fold(
        [resolveText(u.name, locale), resolveText(u.shortName, locale), u.code ?? "", typeLabel(u.unitType)].join(" "),
      );
      const self = (showInactive || active) && (!query || text.includes(query));
      if (self || childMatch) keep.add(u.id);
      return self || childMatch;
    };
    tree.forEach(walk);
    return keep;
  }, [tree, query, showInactive, today, locale, typeLabel]);

  const refresh = () => queryClient.invalidateQueries({ queryKey: UNITS_KEY });

  /** "Go to it": clears the filter, expands the ancestors and brings the existing unit into view. */
  const goTo = (id: string) => {
    const all = units.data ?? [];
    const target = all.find((u) => u.id === id);
    const ancestors = new Set<string>();
    for (let p = target?.parentId ?? null; p; p = all.find((u) => u.id === p)?.parentId ?? null) ancestors.add(p);
    setDialog(null);
    setDuplicate(null);
    setSearch("");
    if (target && !isActiveUnit(target, today)) setShowInactive(true);
    setCollapsed((c) => new Set([...c].filter((x) => !ancestors.has(x))));
    setFocusId(id);
  };
  const mergeInto = (unit: OrgUnit, existingId: string) => {
    setDialog(null);
    setDuplicate(null);
    setPending({ kind: "merge", unit, target: existingId });
  };

  useEffect(() => {
    if (!focusId) return;
    // After the closing dialog has returned focus to its opener, so the row keeps it.
    const timer = window.setTimeout(() => {
      const row = document.getElementById(`unit-row-${focusId}`);
      row?.scrollIntoView({ block: "center" });
      row?.focus({ preventScroll: true });
    }, 50);
    return () => window.clearTimeout(timer);
  }, [focusId]);

  const hasRoot = (units.data ?? []).some((u) => u.parentId === null);

  const toggle = (id: string) =>
    setCollapsed((s) => {
      const next = new Set(s);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });

  const renderNode = (n: UnitNode) => {
    if (!visible.has(n.unit.id)) return null;
    const u = n.unit;
    const active = isActiveUnit(u, today);
    const kids = n.children.filter((c) => visible.has(c.unit.id));
    const isCollapsed = !query && collapsed.has(u.id);
    const name = resolveText(u.name, locale);
    const short = resolveText(u.shortName, locale);
    return (
      <li key={u.id} className="flex flex-col">
        <div
          id={`unit-row-${u.id}`}
          tabIndex={u.id === focusId ? -1 : undefined}
          className={cn(
            "group flex items-center gap-2 rounded-md py-1.5 pe-2 hover:bg-surface-2/70",
            !active && "text-muted",
            u.id === focusId && "bg-accent-soft ring-2 ring-accent/50 outline-none",
          )}
          style={{ paddingInlineStart: `${n.depth * 1.25 + 0.25}rem` }}
        >
          {kids.length > 0 ? (
            <Button
              variant="ghost"
              size="icon-sm"
              aria-expanded={!isCollapsed}
              aria-label={isCollapsed ? t("expand", { name }) : t("collapse", { name })}
              onClick={() => toggle(u.id)}
            >
              <ChevronRight className={cn("transition-transform", !isCollapsed && "rotate-90")} aria-hidden="true" />
            </Button>
          ) : (
            <span className="inline-block size-8 shrink-0" aria-hidden="true" />
          )}
          <div className="flex min-w-0 flex-1 flex-wrap items-center gap-x-2 gap-y-1">
            <span className={cn("font-medium", !active && "line-through decoration-muted/60")}>{name}</span>
            {short ? <span className="text-xs text-muted">({short})</span> : null}
            <Badge variant={active ? "accent" : "outline"}>{typeLabel(u.unitType)}</Badge>
            {u.code ? <code className="font-mono text-xs text-muted">{u.code}</code> : null}
            {!active && u.validTo ? <Badge variant="outline">{t("inactiveSince", { date: localDate(u.validTo) })}</Badge> : null}
            {kids.length > 0 && isCollapsed ? (
              <span className="text-xs text-muted">{t("subUnits", { count: kids.length })}</span>
            ) : null}
          </div>
          <UnitActions
            unit={u}
            name={name}
            active={active}
            onAddChild={() => setDialog({ mode: "create", parent: u })}
            onEdit={() => setDialog({ mode: "edit", unit: u })}
            onPending={(kind) => setPending({ kind, unit: u })}
          />
        </div>
        {kids.length > 0 && !isCollapsed ? <ul className="flex flex-col">{kids.map(renderNode)}</ul> : null}
      </li>
    );
  };

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-end sm:justify-between">
        <div className="flex flex-col gap-3 sm:flex-row sm:items-end">
          <div className="flex w-full max-w-sm flex-col gap-1.5">
            <Label htmlFor={searchId}>{t("searchLabel")}</Label>
            <div className="relative">
              <Search className="pointer-events-none absolute start-3 top-1/2 size-4 -translate-y-1/2 text-muted" aria-hidden="true" />
              <Input
                id={searchId}
                type="search"
                value={search}
                placeholder={t("searchPlaceholder")}
                onChange={(e) => setSearch(e.target.value)}
                className="ps-9"
              />
            </div>
          </div>
          <div className="flex h-10 items-center gap-2">
            <Switch id={inactiveId} checked={showInactive} onCheckedChange={setShowInactive} />
            <Label htmlFor={inactiveId} className="whitespace-nowrap">{t("showInactive")}</Label>
          </div>
        </div>
        <Button onClick={() => setDialog({ mode: "create", parent: null })} disabled={units.isPending || hasRoot}>
          <Plus aria-hidden="true" />
          {t("newRoot")}
        </Button>
      </div>

      {units.isError ? <Callout variant="danger">{problem(units.error)}</Callout> : null}

      <section aria-label={t("treeLabel")} className="rounded-lg border border-border bg-surface p-2 shadow-card sm:p-3">
        {units.isPending ? (
          <div className="flex flex-col gap-2 p-2" aria-busy="true">
            {Array.from({ length: 7 }, (_, i) => (
              <Skeleton key={i} className="h-7" style={{ marginInlineStart: `${(i % 3) * 1.25}rem` }} />
            ))}
          </div>
        ) : tree.length === 0 ? (
          <EmptyState
            icon={Network}
            title={t("emptyTitle")}
            description={t("emptyBody")}
            action={
              <Button onClick={() => setDialog({ mode: "create", parent: null })}>
                <Plus aria-hidden="true" />
                {t("newRoot")}
              </Button>
            }
          />
        ) : visible.size === 0 ? (
          <EmptyState icon={FolderTree} title={t("noMatchesTitle")} className="py-8" />
        ) : (
          <ul className="flex flex-col">{tree.map(renderNode)}</ul>
        )}
      </section>

      <UnitFormDialog
        state={dialog}
        onClose={() => setDialog(null)}
        requiredLocales={requiredLocales}
        duplicateActions={{ units: units.data ?? [], onGoTo: goTo, onMergeInto: mergeInto }}
      />
      <UnitOperations
        key={pending ? `${pending.kind}-${pending.unit.id}` : "none"}
        pending={pending}
        onClose={() => setPending(null)}
        onDone={refresh}
        units={units.data ?? []}
        onDuplicate={setDuplicate}
      />
      <DuplicateUnitDialog hit={duplicate} units={units.data ?? []} onClose={() => setDuplicate(null)} onGoTo={goTo} onMergeInto={mergeInto} />
    </div>
  );
}

function UnitActions({
  unit,
  name,
  active,
  onAddChild,
  onEdit,
  onPending,
}: {
  unit: OrgUnit;
  name: string;
  active: boolean;
  onAddChild: () => void;
  onEdit: () => void;
  onPending: (kind: "move" | "deactivate" | "merge") => void;
}) {
  const t = useTranslations("org");
  const isRoot = unit.parentId === null;
  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <Button variant="ghost" size="icon-sm" aria-label={t("rowActions", { name })}>
          <MoreHorizontal aria-hidden="true" />
        </Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent>
        <DropdownMenuItem onSelect={onAddChild} disabled={!active}>
          <Plus aria-hidden="true" />
          {t("addChild")}
        </DropdownMenuItem>
        <DropdownMenuItem onSelect={onEdit}>
          <Pencil aria-hidden="true" />
          {t("edit")}
        </DropdownMenuItem>
        <DropdownMenuItem onSelect={() => onPending("move")} disabled={isRoot || !active}>
          <MoveRight aria-hidden="true" />
          {t("move")}
        </DropdownMenuItem>
        <DropdownMenuSeparator />
        <DropdownMenuItem destructive onSelect={() => onPending("merge")} disabled={isRoot || !active}>
          <Merge aria-hidden="true" />
          {t("merge")}
        </DropdownMenuItem>
        <DropdownMenuItem destructive onSelect={() => onPending("deactivate")} disabled={isRoot || !active}>
          <Ban aria-hidden="true" />
          {t("deactivate")}
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}

/** The name is already taken under the parent: go to the existing unit, or merge the moved unit into it. */
function DuplicateUnitDialog({
  hit,
  units,
  onClose,
  onGoTo,
  onMergeInto,
}: {
  hit: DuplicateHit | null;
  units: readonly OrgUnit[];
  onClose: () => void;
  onGoTo: (id: string) => void;
  onMergeInto: (unit: OrgUnit, existingId: string) => void;
}) {
  const t = useTranslations("org");
  const tc = useTranslations("common");
  const locale = useLocale();
  const existing = hit?.existingId ? units.find((u) => u.id === hit.existingId) : undefined;
  const name = existing ? resolveText(existing.name, locale) : t("duplicateExisting");
  return (
    <Dialog open={!!hit} onOpenChange={(o) => !o && onClose()}>
      {hit ? (
        <DialogContent
          title={t("duplicateTitle")}
          description={hit.kind === "merge" ? t("duplicateBodyMerge", { name }) : t("duplicateBody", { name })}
        >
          <DialogFooter className="mt-0 border-t-0 pt-0">
            <Button variant="secondary" onClick={onClose}>
              {tc("close")}
            </Button>
            {hit.existingId && hit.kind === "move" ? (
              <Button variant="secondary" onClick={() => onMergeInto(hit.unit, hit.existingId!)}>
                <Merge aria-hidden="true" />
                {t("mergeIntoExisting")}
              </Button>
            ) : null}
            {hit.existingId ? (
              <Button onClick={() => onGoTo(hit.existingId!)}>
                <MoveRight aria-hidden="true" />
                {t("goToUnit")}
              </Button>
            ) : null}
          </DialogFooter>
        </DialogContent>
      ) : null}
    </Dialog>
  );
}

function UnitOperations({
  pending,
  onClose,
  onDone,
  units,
  onDuplicate,
}: {
  pending: Pending;
  onClose: () => void;
  onDone: () => Promise<void>;
  units: readonly OrgUnit[];
  onDuplicate: (hit: DuplicateHit) => void;
}) {
  const t = useTranslations("org");
  const locale = useLocale();
  const format = useFormatter();
  const targetId = useId();
  const dateId = useId();
  const [target, setTarget] = useState<string | null>(pending?.kind === "merge" ? (pending.target ?? null) : null);
  const [date, setDate] = useState(todayIso);
  const unit = pending?.unit;
  const name = unit ? resolveText(unit.name, locale) : "";
  const excluded = useMemo(() => (unit ? subtreeIds(units, unit.id) : new Set<string>()), [units, unit]);

  const close = (open: boolean) => {
    if (!open) {
      setTarget(null);
      setDate(todayIso());
      onClose();
    }
  };

  const dateLabel = date ? format.dateTime(new Date(`${date}T00:00:00`), { dateStyle: "long" }) : "";

  return (
    <>
      <ConfirmDialog
        open={pending?.kind === "move"}
        onOpenChange={close}
        title={t("moveTitle")}
        description={t("moveDescription", { name })}
        confirmLabel={t("move")}
        requireReason
        confirmDisabled={!target}
        onConfirm={async (reason) => {
          if (!unit || !target) return;
          try {
            await orgApi.move(unit.id, target, reason);
          } catch (e) {
            const dup = duplicateOf(e);
            if (!dup) throw e;
            onDuplicate({ kind: "move", unit, existingId: dup.existingId });
            return;
          }
          toast.success(t("moved"));
          setTarget(null);
          await onDone();
        }}
      >
        <div className="flex flex-col gap-1.5">
          <Label htmlFor={targetId} required>
            {t("newParent")}
          </Label>
          <UnitPicker id={targetId} value={target} onChange={setTarget} exclude={excluded} />
        </div>
      </ConfirmDialog>

      <ConfirmDialog
        open={pending?.kind === "deactivate"}
        onOpenChange={close}
        title={t("deactivateTitle")}
        description={t("deactivateDescription", { name })}
        confirmLabel={t("deactivate")}
        destructive
        requireReason
        confirmDisabled={!date}
        onConfirm={async (reason) => {
          if (!unit) return;
          await orgApi.deactivate(unit.id, date, reason);
          toast.success(t("deactivated"));
          await onDone();
        }}
      >
        <div className="flex flex-col gap-1.5">
          <Label htmlFor={dateId} required>
            {t("lastDay")}
          </Label>
          <Input id={dateId} type="date" value={date} onChange={(e) => setDate(e.target.value)} />
        </div>
      </ConfirmDialog>

      <ConfirmDialog
        open={pending?.kind === "merge"}
        onOpenChange={close}
        title={t("mergeTitle")}
        description={t("mergeDescription", { name })}
        confirmLabel={t("merge")}
        destructive
        requireReason
        confirmDisabled={!target || !date}
        onConfirm={async (note) => {
          if (!unit || !target) return;
          try {
            await orgApi.merge(unit.id, target, date, note);
          } catch (e) {
            const dup = duplicateOf(e);
            if (!dup) throw e;
            onDuplicate({ kind: "merge", unit, existingId: dup.existingId });
            return;
          }
          toast.success(t("merged"));
          setTarget(null);
          await onDone();
        }}
      >
        <div className="flex flex-col gap-1.5">
          <Label htmlFor={targetId} required>
            {t("mergeTarget")}
          </Label>
          <UnitPicker id={targetId} value={target} onChange={setTarget} exclude={excluded} />
        </div>
        <div className="flex flex-col gap-1.5">
          <Label htmlFor={dateId} required>
            {t("effectiveDate")}
          </Label>
          <Input id={dateId} type="date" value={date} onChange={(e) => setDate(e.target.value)} />
          <p className="text-xs text-muted">{t("mergeHint", { date: dateLabel })}</p>
        </div>
      </ConfirmDialog>
    </>
  );
}
