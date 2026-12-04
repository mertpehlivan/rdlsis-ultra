"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Ban, ListTree, Pencil, Plus, Search } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useMemo, useState, type FormEvent } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { DataTable, type Column } from "@/components/ui/data-table";
import { Dialog, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { EmptyState } from "@/components/ui/empty-state";
import { FormField } from "@/components/ui/form-field";
import { Input, Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { LocalizedTextInput } from "@/components/ui/localized-text-input";
import { Select } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { toast } from "@/components/ui/toast";
import { referenceAdminApi } from "@/lib/api/endpoints";
import type { LocaleCode, RefItem, RegionProfile } from "@/lib/api/types";
import { fromLocalizedValue, resolveText, toLocalizedValue } from "@/lib/localized";
import { useProblemMessage, useValidationMessage } from "@/lib/use-messages";

/** Mirrors ReferenceController.ItemInput: namespaced lower-case codes, or plain codes that may be upper-case (ISO country codes). */
const CODE_PATTERN = /^((core|tr|az|inst):[a-z0-9_.-]{1,100}|[A-Za-z0-9_]{1,64})$/;

type RegionChoice = RegionProfile | "ANY";

function missingLocales(item: RefItem, required: readonly LocaleCode[]): LocaleCode[] {
  return required.filter((l) => !item.labels[l]?.trim());
}

export function ReferenceItems({ list, requiredLocales }: { list: string; requiredLocales: readonly LocaleCode[] }) {
  const t = useTranslations("reference");
  const tl = useTranslations("locale");
  const locale = useLocale();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const searchId = useId();
  const inactiveId = useId();
  const missingId = useId();
  const [search, setSearch] = useState("");
  const [showInactive, setShowInactive] = useState(true);
  const [onlyMissing, setOnlyMissing] = useState(false);
  const [editing, setEditing] = useState<RefItem | "new" | null>(null);
  const [deactivating, setDeactivating] = useState<RefItem | null>(null);
  const key = ["admin", "reference", "items", list] as const;
  const lists = useQuery({ queryKey: ["admin", "reference", "lists"], queryFn: referenceAdminApi.lists });
  const items = useQuery({ queryKey: key, queryFn: () => referenceAdminApi.items(list) });
  const meta = lists.data?.find((l) => l.code === list);

  const rows = useMemo(() => {
    const q = search.trim().toLocaleLowerCase();
    return (items.data ?? [])
      .filter((i) => showInactive || i.active)
      .filter((i) => !onlyMissing || missingLocales(i, requiredLocales).length > 0)
      .filter(
        (i) =>
          !q ||
          i.code.toLowerCase().includes(q) ||
          [i.labels.tr, i.labels.en, i.labels.az].some((v) => v?.toLocaleLowerCase().includes(q)),
      );
  }, [items.data, search, showInactive, onlyMissing, requiredLocales]);

  const missingCount = (items.data ?? []).filter((i) => i.active && missingLocales(i, requiredLocales).length > 0).length;
  const refresh = async () => {
    await queryClient.invalidateQueries({ queryKey: key });
    void queryClient.invalidateQueries({ queryKey: ["ref", list] });
  };

  const columns: Column<RefItem>[] = [
    {
      id: "label",
      header: t("colLabel"),
      sortValue: (i) => resolveText(i.labels, locale),
      cell: (i) => (
        <div className={i.active ? "flex flex-col" : "flex flex-col text-muted"}>
          <span className="font-medium">{resolveText(i.labels, locale) || i.code}</span>
          <code className="font-mono text-xs text-muted">{i.code}</code>
        </div>
      ),
    },
    {
      id: "translations",
      header: t("colTranslations"),
      cell: (i) => {
        const missing = missingLocales(i, requiredLocales);
        return missing.length === 0 ? (
          <Badge variant="success">{t("complete")}</Badge>
        ) : (
          <Badge variant="warning">{t("missing", { locales: missing.map((l) => tl(l)).join(", ") })}</Badge>
        );
      },
    },
    { id: "sort", header: t("colSort"), sortValue: (i) => i.sortOrder, hideBelow: "md", cell: (i) => i.sortOrder },
    {
      id: "region",
      header: t("colRegion"),
      hideBelow: "md",
      sortValue: (i) => i.region,
      cell: (i) => (i.region ? <Badge variant="outline">{i.region}</Badge> : <span className="text-muted">{t("anyRegion")}</span>),
    },
    {
      id: "active",
      header: t("colActive"),
      sortValue: (i) => (i.active ? 1 : 0),
      cell: (i) => <Badge variant={i.active ? "success" : "outline"}>{i.active ? t("active") : t("inactive")}</Badge>,
    },
  ];

  return (
    <div className="flex flex-col gap-4">
      {meta ? (
        <div className="flex flex-col gap-1">
          <h2 className="font-serif text-xl font-semibold">{resolveText(meta.name, locale) || meta.code}</h2>
          {meta.description ? <p className="max-w-3xl text-sm text-muted">{resolveText(meta.description, locale)}</p> : null}
        </div>
      ) : null}
      {missingCount > 0 ? <Callout variant="warning">{t("missingSummary", { count: missingCount })}</Callout> : null}
      <div className="flex flex-col gap-3 lg:flex-row lg:items-end lg:justify-between">
        <div className="flex flex-col gap-3 sm:flex-row sm:flex-wrap sm:items-end">
          <div className="flex w-full max-w-sm flex-col gap-1.5">
            <Label htmlFor={searchId}>{t("searchItems")}</Label>
            <div className="relative">
              <Search className="pointer-events-none absolute start-3 top-1/2 size-4 -translate-y-1/2 text-muted" aria-hidden="true" />
              <Input id={searchId} type="search" value={search} onChange={(e) => setSearch(e.target.value)} className="ps-9" />
            </div>
          </div>
          <div className="flex h-10 items-center gap-2">
            <Switch id={inactiveId} checked={showInactive} onCheckedChange={setShowInactive} />
            <Label htmlFor={inactiveId} className="whitespace-nowrap">{t("showInactive")}</Label>
          </div>
          <div className="flex h-10 items-center gap-2">
            <Switch id={missingId} checked={onlyMissing} onCheckedChange={setOnlyMissing} />
            <Label htmlFor={missingId} className="whitespace-nowrap">{t("onlyMissing")}</Label>
          </div>
        </div>
        <Button onClick={() => setEditing("new")}>
          <Plus aria-hidden="true" />
          {t("newItem")}
        </Button>
      </div>
      {items.isError ? <Callout variant="danger">{problem(items.error)}</Callout> : null}
      <DataTable
        caption={t("itemsCaption")}
        columns={columns}
        rows={items.data ? rows : undefined}
        getRowId={(i) => i.code}
        loading={items.isPending}
        empty={<EmptyState icon={ListTree} title={t("noItems")} description={t("noItemsBody")} />}
        rowActions={(i) => (
          <div className="flex justify-end gap-1">
            <Button variant="ghost" size="icon-sm" aria-label={t("editItem", { code: i.code })} onClick={() => setEditing(i)}>
              <Pencil aria-hidden="true" />
            </Button>
            {i.active ? (
              <Button variant="ghost" size="icon-sm" aria-label={t("deactivateItem", { code: i.code })} onClick={() => setDeactivating(i)}>
                <Ban aria-hidden="true" />
              </Button>
            ) : null}
          </div>
        )}
      />
      <ItemDialog
        list={list}
        hierarchical={meta?.hierarchical ?? false}
        items={items.data ?? []}
        state={editing}
        requiredLocales={requiredLocales}
        onClose={() => setEditing(null)}
        onSaved={refresh}
      />
      <ConfirmDialog
        open={!!deactivating}
        onOpenChange={(o) => !o && setDeactivating(null)}
        title={t("deactivateTitle")}
        description={deactivating ? t("deactivateDescription", { label: resolveText(deactivating.labels, locale) || deactivating.code }) : ""}
        confirmLabel={t("deactivate")}
        destructive
        onConfirm={async () => {
          if (!deactivating) return;
          await referenceAdminApi.deactivate(list, deactivating.code);
          toast.success(t("deactivated"));
          await refresh();
        }}
      />
    </div>
  );
}

function ItemDialog({
  list,
  hierarchical,
  items,
  state,
  requiredLocales,
  onClose,
  onSaved,
}: {
  list: string;
  hierarchical: boolean;
  items: RefItem[];
  state: RefItem | "new" | null;
  requiredLocales: readonly LocaleCode[];
  onClose: () => void;
  onSaved: () => Promise<void>;
}) {
  const t = useTranslations("reference");
  return (
    <Dialog open={state !== null} onOpenChange={(o) => !o && onClose()}>
      {state !== null ? (
        <DialogContent size="lg" title={state === "new" ? t("newItem") : t("editItemTitle")} description={state === "new" ? undefined : state.code}>
          <ItemForm
            key={state === "new" ? "new" : state.code}
            list={list}
            hierarchical={hierarchical}
            items={items}
            item={state === "new" ? null : state}
            requiredLocales={requiredLocales}
            onClose={onClose}
            onSaved={onSaved}
          />
        </DialogContent>
      ) : null}
    </Dialog>
  );
}

function ItemForm({
  list,
  hierarchical,
  items,
  item,
  requiredLocales,
  onClose,
  onSaved,
}: {
  list: string;
  hierarchical: boolean;
  items: RefItem[];
  item: RefItem | null;
  requiredLocales: readonly LocaleCode[];
  onClose: () => void;
  onSaved: () => Promise<void>;
}) {
  const t = useTranslations("reference");
  const tc = useTranslations("common");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const locale = useLocale();
  const activeId = useId();
  const [code, setCode] = useState(item?.code ?? "");
  const [parent, setParent] = useState(item?.parentCode ?? "");
  const [labels, setLabels] = useState(toLocalizedValue(item?.labels));
  const [sort, setSort] = useState(String(item?.sortOrder ?? 0));
  const [active, setActive] = useState(item?.active ?? true);
  const [region, setRegion] = useState<RegionChoice>(item?.region ?? "ANY");
  const [metaText, setMetaText] = useState(item?.meta && Object.keys(item.meta).length ? JSON.stringify(item.meta, null, 2) : "");
  const [touched, setTouched] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const codeOk = CODE_PATTERN.test(code.trim());
  const sortOk = /^-?\d{1,6}$/.test(sort.trim());
  const missing = requiredLocales.filter((l) => !labels[l].trim());
  let metaValue: Record<string, unknown> | null = null;
  let metaOk = true;
  if (metaText.trim()) {
    try {
      const parsed: unknown = JSON.parse(metaText);
      if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) metaValue = parsed as Record<string, unknown>;
      else metaOk = false;
    } catch {
      metaOk = false;
    }
  }

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setTouched(true);
    if (!codeOk || !sortOk || missing.length > 0 || !metaOk) return;
    setPending(true);
    setError(null);
    try {
      await referenceAdminApi.upsert(list, {
        code: code.trim(),
        parentCode: hierarchical && parent ? parent : null,
        sortOrder: Number(sort),
        active,
        region: region === "ANY" ? null : region,
        labels: fromLocalizedValue(labels),
        meta: metaValue,
      });
      toast.success(t("saved"));
      await onSaved();
      onClose();
    } catch (err) {
      setError(problem(err));
    } finally {
      setPending(false);
    }
  };

  const parentOptions = [
    { value: "__none", label: t("noParent") },
    ...items.filter((i) => i.code !== item?.code).map((i) => ({ value: i.code, label: resolveText(i.labels, locale) || i.code })),
  ];

  return (
    <form onSubmit={submit} noValidate className="flex flex-col gap-5">
      {error ? <Callout variant="danger">{error}</Callout> : null}
      <FormField label={t("code")} hint={t("codeHint")} error={touched && !codeOk ? vm("invalid") : undefined} required>
        {(p) => (
          <Input
            {...p}
            value={code}
            onChange={(e) => setCode(e.target.value)}
            readOnly={!!item}
            spellCheck={false}
            className="font-mono read-only:bg-surface-2"
            maxLength={110}
          />
        )}
      </FormField>
      <LocalizedTextInput
        label={t("labels")}
        value={labels}
        onChange={setLabels}
        required={requiredLocales}
        error={touched && missing.length > 0 ? vm("missingTranslations") : undefined}
        maxLength={300}
      />
      <div className="grid gap-5 sm:grid-cols-3">
        <FormField label={t("colSort")} error={touched && !sortOk ? vm("invalid") : undefined}>
          {(p) => <Input {...p} value={sort} inputMode="numeric" onChange={(e) => setSort(e.target.value)} />}
        </FormField>
        <FormField label={t("colRegion")} hint={t("regionHint")}>
          {(p) => (
            <Select<RegionChoice>
              {...p}
              value={region}
              onValueChange={setRegion}
              options={[
                { value: "ANY", label: t("anyRegion") },
                { value: "TR", label: t("regionTR") },
                { value: "AZ", label: t("regionAZ") },
              ]}
            />
          )}
        </FormField>
        <div className="flex items-end gap-3 pb-2">
          <Switch id={activeId} checked={active} onCheckedChange={setActive} />
          <Label htmlFor={activeId}>{t("active")}</Label>
        </div>
      </div>
      {hierarchical ? (
        <FormField label={t("parent")}>
          {(p) => (
            <Select<string> {...p} value={parent || "__none"} onValueChange={(v) => setParent(v === "__none" ? "" : v)} options={parentOptions} />
          )}
        </FormField>
      ) : null}
      <FormField label={t("meta")} hint={t("metaHint")} error={touched && !metaOk ? t("metaInvalid") : undefined}>
        {(p) => (
          <Textarea {...p} value={metaText} onChange={(e) => setMetaText(e.target.value)} rows={5} spellCheck={false} className="font-mono text-xs" />
        )}
      </FormField>
      <DialogFooter>
        <Button variant="secondary" onClick={onClose}>
          {tc("cancel")}
        </Button>
        <Button type="submit" loading={pending}>
          {tc("save")}
        </Button>
      </DialogFooter>
    </form>
  );
}
