"use client";

import { Eye, Microscope, Pencil, Plus, Trash2 } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { EmptyState } from "@/components/ui/empty-state";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { LocalizedTextInput } from "@/components/ui/localized-text-input";
import { Switch } from "@/components/ui/switch";
import { toast } from "@/components/ui/toast";
import { RefSelect, useRefLabel } from "@/features/reference/ref-options";
import type { CvContact, PersonVisibility, ResearchArea, ResearchAreaInput, VisibilityInput } from "@/lib/api/ops-types";
import type { Uuid } from "@/lib/api/types";
import { fromLocalizedValue, resolveText, toLocalizedValue } from "@/lib/localized";
import { useProblemMessage } from "@/lib/use-messages";
import { InlineForm, SectionCard, useSaver } from "./cv-sections";

/* ---------------------------------------------------------------- visibility (M7) */

type SectionKey = "employmentPublic" | "languagesPublic" | "researchAreasPublic" | "contactPublic";

const SECTIONS: { key: SectionKey; label: "visEmployment" | "visLanguages" | "visResearchAreas" | "visContact" }[] = [
  { key: "researchAreasPublic", label: "visResearchAreas" },
  { key: "employmentPublic", label: "visEmployment" },
  { key: "languagesPublic", label: "visLanguages" },
  { key: "contactPublic", label: "visContact" },
];

export interface VisibilityCardProps {
  visibility: PersonVisibility;
  contact: CvContact;
  onSave: (input: VisibilityInput) => Promise<unknown>;
  /** Contact visibility travels with the contact details (PUT …/contact). */
  onSaveContact: (contact: CvContact) => Promise<unknown>;
  onSaved: () => Promise<void> | void;
}

/**
 * Whether the public researcher profile and each of its sections are shown (M7: profiles are opt-in,
 * employment history and languages hidden until the person turns them on). Each switch saves at once.
 */
export function VisibilityCard({ visibility, contact, onSave, onSaveContact, onSaved }: VisibilityCardProps) {
  const t = useTranslations("cvProfile");
  const problem = useProblemMessage();
  const ids = useId();
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const change = async (key: "publicProfile" | SectionKey, value: boolean) => {
    setBusy(key);
    setError(null);
    try {
      if (key === "contactPublic") await onSaveContact({ ...contact, contactPublic: value });
      else await onSave({ [key]: value });
      toast.success(t("visibilitySaved"));
      await onSaved();
    } catch (e) {
      setError(problem(e));
    } finally {
      setBusy(null);
    }
  };

  return (
    <SectionCard icon={Eye} title={t("visibilityTitle")} description={t("visibilityDescription")}>
      {error ? <Callout variant="danger">{error}</Callout> : null}
      <div className="flex items-start gap-3 rounded-md border border-border p-4">
        <Switch
          id={`${ids}-profile`}
          checked={visibility.publicProfile}
          disabled={busy !== null}
          onCheckedChange={(v) => void change("publicProfile", v)}
          aria-describedby={`${ids}-profile-hint`}
        />
        <div className="flex min-w-0 flex-col gap-1">
          <Label htmlFor={`${ids}-profile`}>{t("visPublicProfile")}</Label>
          <p id={`${ids}-profile-hint`} className="text-xs leading-5 text-muted">
            {t("visPublicProfileHint")}
          </p>
        </div>
      </div>
      <fieldset className="flex flex-col gap-3" aria-describedby={`${ids}-sections-hint`}>
        <legend className="sr-only">{t("visibilityTitle")}</legend>
        <p id={`${ids}-sections-hint`} className="text-xs text-muted">
          {t("visSectionsHint")}
        </p>
        <ul className="flex flex-col divide-y divide-border rounded-md border border-border">
          {SECTIONS.map((s) => {
            const on = visibility[s.key];
            return (
              <li key={s.key} className="flex items-center justify-between gap-3 px-4 py-3">
                <Label htmlFor={`${ids}-${s.key}`} className="min-w-0">
                  {t(s.label)}
                </Label>
                <span className="flex shrink-0 items-center gap-3">
                  <Badge variant={on && visibility.publicProfile ? "success" : "outline"}>{on ? t("visOn") : t("visOff")}</Badge>
                  <Switch
                    id={`${ids}-${s.key}`}
                    checked={on}
                    disabled={busy !== null}
                    onCheckedChange={(v) => void change(s.key, v)}
                  />
                </span>
              </li>
            );
          })}
        </ul>
      </fieldset>
    </SectionCard>
  );
}

/* ---------------------------------------------------------------- research areas (T4) */

interface AreaForm {
  area: Record<"tr" | "en" | "az", string>;
  subArea: Record<"tr" | "en" | "az", string>;
  keywords: string;
  classificationCode: string;
}

const EMPTY_AREA: AreaForm = {
  area: toLocalizedValue(null),
  subArea: toLocalizedValue(null),
  keywords: "",
  classificationCode: "",
};

function toAreaForm(a: ResearchArea): AreaForm {
  return {
    area: toLocalizedValue(a.area),
    subArea: toLocalizedValue(a.subArea),
    keywords: a.keywords.join(", "),
    classificationCode: a.classificationCode ?? "",
  };
}

function splitKeywords(text: string): string[] {
  return [...new Set(text.split(/[,;\n]/).map((k) => k.trim()).filter(Boolean))].slice(0, 50).map((k) => k.slice(0, 200));
}

export interface ResearchAreasSectionProps {
  items: readonly ResearchArea[];
  onSave: (id: Uuid | null, input: ResearchAreaInput) => Promise<unknown>;
  onRemove: (id: Uuid) => Promise<unknown>;
  onChanged: () => Promise<void> | void;
}

/** Fields of expertise: area / sub-area per language, keywords and an optional OECD FORD field. */
export function ResearchAreasSection({ items, onSave, onRemove, onChanged }: ResearchAreasSectionProps) {
  const t = useTranslations("cvProfile");
  const locale = useLocale();
  const fieldLabel = useRefLabel("research_field");
  const saver = useSaver();
  const [editing, setEditing] = useState<Uuid | "new" | null>(null);
  const [removing, setRemoving] = useState<ResearchArea | null>(null);
  const [form, setForm] = useState<AreaForm>(EMPTY_AREA);
  const [touched, setTouched] = useState(false);
  const areaOk = !!(form.area.tr.trim() || form.area.en.trim() || form.area.az.trim());
  const sorted = [...items].sort((a, b) => a.sortOrder - b.sortOrder);
  const name = (a: ResearchArea) => resolveText(a.area, locale) || "—";

  const open = (a: ResearchArea | null) => {
    setForm(a ? toAreaForm(a) : EMPTY_AREA);
    setTouched(false);
    saver.setError(null);
    setEditing(a ? a.id : "new");
  };

  const submit = () => {
    setTouched(true);
    if (!areaOk || editing === null) return;
    const current = editing === "new" ? null : items.find((i) => i.id === editing);
    const sub = fromLocalizedValue(form.subArea);
    void saver.run(
      () =>
        onSave(current ? current.id : null, {
          ...(current ? { version: current.version, sortOrder: current.sortOrder } : { sortOrder: items.length * 10 }),
          area: fromLocalizedValue(form.area),
          subArea: sub.tr || sub.en || sub.az ? sub : null,
          keywords: splitKeywords(form.keywords),
          classificationCode: form.classificationCode || null,
        }),
      async () => {
        toast.success(t("researchAreaSaved"));
        setEditing(null);
        await onChanged();
      },
    );
  };

  return (
    <SectionCard
      icon={Microscope}
      title={t("researchAreasTitle")}
      description={t("researchAreasDescription")}
      action={
        editing === null ? (
          <Button size="sm" onClick={() => open(null)}>
            <Plus aria-hidden="true" />
            {t("addResearchArea")}
          </Button>
        ) : null
      }
    >
      {sorted.length === 0 ? (
        <EmptyState icon={Microscope} title={t("noResearchAreas")} description={t("noResearchAreasBody")} className="py-6" />
      ) : (
        <ul className="flex flex-col divide-y divide-border rounded-md border border-border">
          {sorted.map((a) => {
            const sub = resolveText(a.subArea, locale);
            return (
              <li key={a.id} className="flex flex-col gap-2 p-4 sm:flex-row sm:items-start sm:justify-between">
                <div className="flex min-w-0 flex-col gap-1.5">
                  <p className="font-medium break-words">
                    {name(a)}
                    {sub ? <span className="font-normal text-muted">{` · ${sub}`}</span> : null}
                  </p>
                  {a.classificationCode ? (
                    <p className="text-sm text-muted">
                      {t("researchField")}
                      {": "}
                      {fieldLabel(a.classificationCode)}
                    </p>
                  ) : null}
                  {a.keywords.length > 0 ? (
                    <ul className="flex flex-wrap gap-1.5" aria-label={t("keywords")}>
                      {a.keywords.map((k) => (
                        <li key={k}>
                          <Badge variant="outline">{k}</Badge>
                        </li>
                      ))}
                    </ul>
                  ) : null}
                </div>
                <div className="flex shrink-0 gap-1">
                  <Button variant="ghost" size="icon-sm" aria-label={t("editItem", { name: name(a) })} onClick={() => open(a)}>
                    <Pencil aria-hidden="true" />
                  </Button>
                  <Button variant="ghost" size="icon-sm" aria-label={t("removeItem", { name: name(a) })} onClick={() => setRemoving(a)}>
                    <Trash2 aria-hidden="true" />
                  </Button>
                </div>
              </li>
            );
          })}
        </ul>
      )}

      {editing !== null ? (
        <InlineForm
          title={editing === "new" ? t("addResearchArea") : t("editResearchArea")}
          error={saver.error}
          pending={saver.pending}
          onReload={
            saver.stale
              ? () => {
                  saver.setError(null);
                  setEditing(null);
                  void onChanged();
                }
              : undefined
          }
          onSubmit={submit}
          onCancel={() => setEditing(null)}
        >
          <LocalizedTextInput
            label={t("area")}
            value={form.area}
            onChange={(v) => setForm({ ...form, area: v })}
            required={[]}
            error={touched && !areaOk ? t("areaRequired") : undefined}
            maxLength={300}
          />
          <LocalizedTextInput label={t("subArea")} value={form.subArea} onChange={(v) => setForm({ ...form, subArea: v })} required={[]} maxLength={300} />
          <div className="grid gap-5 sm:grid-cols-2">
            <FormField label={t("keywords")} hint={t("keywordsHint")}>
              {(p) => <Input {...p} value={form.keywords} onChange={(e) => setForm({ ...form, keywords: e.target.value })} />}
            </FormField>
            <FormField label={t("researchField")} hint={t("researchFieldHint")}>
              {(p) => (
                <RefSelect
                  {...p}
                  list="research_field"
                  clearable
                  value={form.classificationCode || null}
                  onChange={(v) => setForm({ ...form, classificationCode: v ?? "" })}
                />
              )}
            </FormField>
          </div>
        </InlineForm>
      ) : null}

      <ConfirmDialog
        open={!!removing}
        onOpenChange={(o) => !o && setRemoving(null)}
        title={t("removeResearchAreaTitle")}
        description={removing ? t("removeResearchAreaDescription", { name: name(removing) }) : ""}
        confirmLabel={t("remove")}
        destructive
        onConfirm={async () => {
          if (!removing) return;
          await onRemove(removing.id);
          toast.success(t("removed"));
          await onChanged();
        }}
      />
    </SectionCard>
  );
}
