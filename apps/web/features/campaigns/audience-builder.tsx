"use client";

import { useQuery } from "@tanstack/react-query";
import { UsersRound, X } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useState, type ReactNode } from "react";
import { Badge } from "@/components/ui/badge";
import { Callout } from "@/components/ui/callout";
import { Checkbox } from "@/components/ui/checkbox";
import { Combobox } from "@/components/ui/combobox";
import { FieldGroup, FormField } from "@/components/ui/form-field";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { UnitPicker } from "@/features/org/unit-picker";
import { useUnitNames } from "@/features/org/units";
import { RefSelect, useRefLabel } from "@/features/reference/ref-options";
import { accessApi, campaignsApi } from "@/lib/api/endpoints";
import { AUDIENCE_PERSON_STATUSES, type Audience } from "@/lib/api/ops-types";
import type { Uuid } from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { useDebounced } from "@/lib/use-debounced";
import { useProblemMessage } from "@/lib/use-messages";

export const EMPTY_AUDIENCE: Audience = {
  unitIds: null,
  staffPositions: null,
  academicTitles: null,
  roles: null,
  personStatuses: ["ACTIVE"],
  hasAccount: null,
  hasOrcid: null,
};

type Tri = "any" | "yes" | "no";
const toTri = (v: boolean | null): Tri => (v === null ? "any" : v ? "yes" : "no");
const fromTri = (v: Tri): boolean | null => (v === "any" ? null : v === "yes");

function add(list: string[] | null, value: string | null): string[] | null {
  if (!value) return list;
  const next = [...(list ?? [])];
  if (!next.includes(value)) next.push(value);
  return next;
}

function remove(list: string[] | null, value: string): string[] | null {
  const next = (list ?? []).filter((v) => v !== value);
  return next.length ? next : null;
}

function Chips({ items, label, onRemove, removeLabel }: { items: string[] | null; label: (v: string) => string; onRemove: (v: string) => void; removeLabel: (name: string) => string }) {
  if (!items || items.length === 0) return null;
  return (
    <ul className="flex flex-wrap gap-2">
      {items.map((v) => (
        <li key={v}>
          <span className="inline-flex items-center gap-1 rounded-full border border-accent/30 bg-accent-soft py-0.5 ps-3 pe-1 text-xs font-medium text-accent">
            {label(v)}
            <button
              type="button"
              onClick={() => onRemove(v)}
              aria-label={removeLabel(label(v))}
              className="inline-flex size-5 items-center justify-center rounded-full hover:bg-accent/15"
            >
              <X className="size-3" aria-hidden="true" />
            </button>
          </span>
        </li>
      ))}
    </ul>
  );
}

function Criterion({ title, hint, children }: { title: ReactNode; hint?: ReactNode; children: ReactNode }) {
  return (
    <div className="flex flex-col gap-2 rounded-md border border-border p-4">
      <p className="text-sm font-medium">{title}</p>
      {hint ? <p className="text-xs text-muted">{hint}</p> : null}
      {children}
    </div>
  );
}

/**
 * Audience definition: each list is OR-ed internally, the criteria are AND-ed. The preview shows the
 * live recipient count (one per address) and a sample, exactly as the server will resolve it now;
 * the audience is snapshotted again when sending starts.
 */
export function AudienceBuilder({ value, onChange, disabled }: { value: Audience; onChange: (a: Audience) => void; disabled?: boolean }) {
  const t = useTranslations("campaigns.audience");
  const locale = useLocale();
  const { path } = useUnitNames();
  const positionLabel = useRefLabel("staff_position");
  const titleLabel = useRefLabel("academic_title");
  // Role names come from role administration; without that permission the criterion is not offered.
  const roles = useQuery({ queryKey: ["admin", "roles"], queryFn: accessApi.roles, retry: false, staleTime: 5 * 60_000 });
  const roleLabel = (code: string) => {
    const r = roles.data?.find((x) => x.code === code);
    return r ? resolveText(r.name, locale) || code : code;
  };
  const [unitDraft, setUnitDraft] = useState<Uuid | null>(null);
  const set = (patch: Partial<Audience>) => onChange({ ...value, ...patch });
  const statuses = value.personStatuses && value.personStatuses.length > 0 ? value.personStatuses : ["ACTIVE"];

  return (
    <div className="flex flex-col gap-4">
      <p className="text-sm text-muted">{t("logicHint")}</p>
      <div className="grid gap-4 lg:grid-cols-2">
        <Criterion title={t("units")} hint={t("unitsHint")}>
          <UnitPicker
            aria-label={t("addUnit")}
            placeholder={t("addUnit")}
            disabled={disabled}
            value={unitDraft}
            exclude={new Set(value.unitIds ?? [])}
            onChange={(id) => {
              setUnitDraft(null);
              if (id) set({ unitIds: add(value.unitIds, id) });
            }}
          />
          <Chips items={value.unitIds} label={(id) => path(id) || id} onRemove={(id) => set({ unitIds: remove(value.unitIds, id) })} removeLabel={(n) => t("remove", { name: n })} />
        </Criterion>
        <Criterion title={t("staffPositions")}>
          <RefSelect
            list="staff_position"
            aria-label={t("addStaffPosition")}
            placeholder={t("addStaffPosition")}
            disabled={disabled}
            value={null}
            exclude={value.staffPositions ?? []}
            onChange={(v) => set({ staffPositions: add(value.staffPositions, v) })}
          />
          <Chips
            items={value.staffPositions}
            label={positionLabel}
            onRemove={(v) => set({ staffPositions: remove(value.staffPositions, v) })}
            removeLabel={(n) => t("remove", { name: n })}
          />
        </Criterion>
        <Criterion title={t("academicTitles")} hint={t("academicTitlesHint")}>
          <RefSelect
            list="academic_title"
            aria-label={t("addAcademicTitle")}
            placeholder={t("addAcademicTitle")}
            disabled={disabled}
            value={null}
            exclude={value.academicTitles ?? []}
            onChange={(v) => set({ academicTitles: add(value.academicTitles, v) })}
          />
          <Chips
            items={value.academicTitles}
            label={titleLabel}
            onRemove={(v) => set({ academicTitles: remove(value.academicTitles, v) })}
            removeLabel={(n) => t("remove", { name: n })}
          />
        </Criterion>
        <Criterion title={t("roles")} hint={roles.isError ? t("rolesUnavailable") : t("rolesHint")}>
          {roles.isError ? null : (
            <Combobox
              aria-label={t("addRole")}
              placeholder={t("addRole")}
              disabled={disabled}
              loading={roles.isPending}
              value={null}
              options={(roles.data ?? []).map((r) => ({
                value: r.code,
                label: resolveText(r.name, locale) || r.code,
                description: r.code,
                disabled: (value.roles ?? []).includes(r.code),
              }))}
              onChange={(v) => set({ roles: add(value.roles, v) })}
            />
          )}
          <Chips items={value.roles} label={roleLabel} onRemove={(v) => set({ roles: remove(value.roles, v) })} removeLabel={(n) => t("remove", { name: n })} />
        </Criterion>
      </div>
      <div className="grid gap-4 md:grid-cols-3">
        <FieldGroup legend={t("personStatus")} hint={t("personStatusHint")} className="rounded-md border border-border p-4">
          <div className="flex flex-wrap gap-4">
            {AUDIENCE_PERSON_STATUSES.map((s) => (
              <label key={s} className="flex items-center gap-2 text-sm">
                <Checkbox
                  disabled={disabled}
                  checked={statuses.includes(s)}
                  onCheckedChange={(on) => {
                    const next = on === true ? [...new Set([...statuses, s])] : statuses.filter((x) => x !== s);
                    set({ personStatuses: next.length ? next : ["ACTIVE"] });
                  }}
                />
                {t(`status.${s}`)}
              </label>
            ))}
          </div>
        </FieldGroup>
        <div className="rounded-md border border-border p-4">
          <FormField label={t("hasAccount")}>
            {(p) => (
              <Select<Tri>
                {...p}
                disabled={disabled}
                value={toTri(value.hasAccount)}
                onValueChange={(v) => set({ hasAccount: fromTri(v) })}
                options={[
                  { value: "any", label: t("any") },
                  { value: "yes", label: t("accountYes") },
                  { value: "no", label: t("accountNo") },
                ]}
              />
            )}
          </FormField>
        </div>
        <div className="rounded-md border border-border p-4">
          <FormField label={t("hasOrcid")}>
            {(p) => (
              <Select<Tri>
                {...p}
                disabled={disabled}
                value={toTri(value.hasOrcid)}
                onValueChange={(v) => set({ hasOrcid: fromTri(v) })}
                options={[
                  { value: "any", label: t("any") },
                  { value: "yes", label: t("orcidYes") },
                  { value: "no", label: t("orcidNo") },
                ]}
              />
            )}
          </FormField>
        </div>
      </div>
    </div>
  );
}

/** Live audience size and a sample of recipients (debounced; recomputed on every change). */
export function AudiencePreviewPanel({ audience }: { audience: Audience }) {
  const t = useTranslations("campaigns.audience");
  const problem = useProblemMessage();
  const debounced = useDebounced(audience, 500);
  const preview = useQuery({
    queryKey: ["admin", "communication", "preview", debounced],
    queryFn: () => campaignsApi.preview(debounced),
    placeholderData: (prev) => prev,
  });
  return (
    <section aria-labelledby="audience-preview" className="flex flex-col gap-3 rounded-lg border border-border bg-surface-2/50 p-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 id="audience-preview" className="flex items-center gap-2 text-sm font-semibold">
          <UsersRound className="size-4 text-accent" aria-hidden="true" />
          {t("previewTitle")}
        </h3>
        <p className="text-sm" aria-live="polite" aria-atomic="true">
          {preview.isPending ? (
            t("counting")
          ) : preview.isError ? null : (
            <span className="font-semibold">{t("recipientCount", { count: preview.data.count })}</span>
          )}
          {preview.isFetching && !preview.isPending ? <span className="sr-only">{t("counting")}</span> : null}
        </p>
      </div>
      {preview.isError ? <Callout variant="danger">{problem(preview.error)}</Callout> : null}
      {preview.isPending ? (
        <Skeleton className="h-24 w-full" />
      ) : preview.data && preview.data.sample.length > 0 ? (
        <div className={preview.isFetching ? "opacity-60 transition-opacity" : undefined}>
          <p className="mb-2 text-xs text-muted">{t("sampleHint", { shown: preview.data.sample.length })}</p>
          <div className="overflow-x-auto rounded-md border border-border bg-surface">
            <table className="w-full border-collapse text-sm">
              <caption className="sr-only">{t("sampleCaption")}</caption>
              <thead className="bg-surface-2">
                <tr className="border-b border-border">
                  <th scope="col" className="px-3 py-2 text-start font-medium">
                    {t("colName")}
                  </th>
                  <th scope="col" className="px-3 py-2 text-start font-medium">
                    {t("colEmail")}
                  </th>
                  <th scope="col" className="hidden px-3 py-2 text-start font-medium sm:table-cell">
                    {t("colLanguage")}
                  </th>
                  <th scope="col" className="hidden px-3 py-2 text-start font-medium sm:table-cell">
                    {t("colAccount")}
                  </th>
                </tr>
              </thead>
              <tbody className="divide-y divide-border">
                {preview.data.sample.map((r) => (
                  <tr key={r.personId}>
                    <td className="px-3 py-2">{r.name}</td>
                    <td className="px-3 py-2 break-all">{r.email}</td>
                    <td className="hidden px-3 py-2 uppercase sm:table-cell">{r.locale ?? "–"}</td>
                    <td className="hidden px-3 py-2 sm:table-cell">
                      {r.hasAccount ? <Badge variant="success">{t("accountYesShort")}</Badge> : <Badge variant="outline">{t("accountNoShort")}</Badge>}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      ) : preview.data ? (
        <p className="text-sm text-muted">{t("noRecipients")}</p>
      ) : null}
    </section>
  );
}
