"use client";

import { Briefcase, Globe2, Languages, Pencil, Phone, Plus, Trash2 } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState, type FormEvent, type ReactNode } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card";
import { EmptyState } from "@/components/ui/empty-state";
import { FormField, type FieldControlProps } from "@/components/ui/form-field";
import { Input, Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { toast } from "@/components/ui/toast";
import { RefSelect, useRefLabel } from "@/features/reference/ref-options";
import {
  CEFR_LEVELS,
  LANGUAGE_SKILLS,
  type CefrLevel,
  type ContactInput,
  type CvContact,
  type Employment,
  type EmploymentInput,
  type LanguageInput,
  type LanguageSkill,
  type LanguageSkillKind,
} from "@/lib/api/ops-types";
import { isApiError } from "@/lib/api/errors";
import type { Uuid } from "@/lib/api/types";
import { useLocalDate } from "@/lib/use-format";
import { useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { ROR_PATTERN } from "@/lib/validation-keys";
import { isCefr, parseYear, useEmploymentPeriod, useMonthOptions } from "./cv-format";

/* ---------------------------------------------------------------- shared */

export function SectionCard({
  icon: Icon,
  title,
  description,
  action,
  children,
}: {
  icon: typeof Briefcase;
  title: ReactNode;
  description?: ReactNode;
  action?: ReactNode;
  children: ReactNode;
}) {
  return (
    <Card>
      <CardHeader className="sm:flex-row sm:items-start sm:justify-between sm:gap-4">
        <div className="flex items-start gap-3">
          <span className="mt-0.5 flex size-8 shrink-0 items-center justify-center rounded-md bg-accent-soft text-accent">
            <Icon className="size-4" aria-hidden="true" />
          </span>
          <div className="flex flex-col gap-1">
            <CardTitle>{title}</CardTitle>
            {description ? <CardDescription>{description}</CardDescription> : null}
          </div>
        </div>
        {action ? <div className="shrink-0">{action}</div> : null}
      </CardHeader>
      <CardContent className="flex flex-col gap-5">{children}</CardContent>
    </Card>
  );
}

export function InlineForm({
  title,
  error,
  pending,
  onSubmit,
  onCancel,
  onReload,
  children,
}: {
  title: ReactNode;
  error: string | null;
  pending: boolean;
  onSubmit: () => void;
  onCancel: () => void;
  /** Offered after a 409 stale_version: discard the edit and load the stored entry. */
  onReload?: () => void;
  children: ReactNode;
}) {
  const tc = useTranslations("common");
  const t = useTranslations("cvProfile");
  const submit = (e: FormEvent) => {
    e.preventDefault();
    onSubmit();
  };
  return (
    <form onSubmit={submit} noValidate className="flex flex-col gap-5 rounded-md border border-border bg-surface-2/50 p-4 sm:p-5">
      <h3 className="font-serif text-base font-semibold">{title}</h3>
      {error ? (
        <Callout
          variant="danger"
          role="alert"
          action={
            onReload ? (
              <Button type="button" size="sm" variant="secondary" onClick={onReload}>
                {t("reloadEntry")}
              </Button>
            ) : undefined
          }
        >
          {error}
        </Callout>
      ) : null}
      {children}
      <div className="flex flex-col-reverse gap-2 sm:flex-row sm:justify-end">
        <Button variant="secondary" onClick={onCancel}>
          {tc("cancel")}
        </Button>
        <Button type="submit" loading={pending}>
          {tc("save")}
        </Button>
      </div>
    </form>
  );
}

/** Runs a save with pending / translated error state. */
export function useSaver() {
  const problem = useProblemMessage();
  const [pending, setPending] = useState(false);
  const [error, setErrorState] = useState<string | null>(null);
  /** The entry was changed elsewhere (409 stale_version): offer to reload instead of retrying blindly. */
  const [stale, setStale] = useState(false);
  const setError = (message: string | null) => {
    setErrorState(message);
    if (message === null) setStale(false);
  };
  const run = async (fn: () => Promise<unknown>, done: () => void | Promise<void>) => {
    setPending(true);
    setError(null);
    try {
      await fn();
      await done();
    } catch (e) {
      setStale(isApiError(e) && e.code === "stale_version");
      setErrorState(problem(e));
    } finally {
      setPending(false);
    }
  };
  return { pending, error, stale, setError, run };
}

/* ---------------------------------------------------------------- contact (Ş4) */

const WEBSITE = /^https?:\/\/\S+$/;

export interface ContactCardProps {
  contact: CvContact;
  onSave: (input: ContactInput) => Promise<unknown>;
  onSaved: () => Promise<void> | void;
}

export function ContactCard(props: ContactCardProps) {
  // Re-mount on server changes so the form shows the stored values.
  return <ContactForm key={JSON.stringify(props.contact)} {...props} />;
}

function ContactForm({ contact, onSave, onSaved }: ContactCardProps) {
  const t = useTranslations("cvProfile");
  const tc = useTranslations("common");
  const vm = useValidationMessage();
  const saver = useSaver();
  const [form, setForm] = useState({
    phone: contact.phone ?? "",
    office: contact.office ?? "",
    website: contact.website ?? "",
  });
  const [touched, setTouched] = useState(false);
  const websiteOk = form.website.trim() === "" || WEBSITE.test(form.website.trim());
  const dirty =
    form.phone !== (contact.phone ?? "") ||
    form.office !== (contact.office ?? "") ||
    form.website !== (contact.website ?? "");
  const hasAny = !!(form.phone.trim() || form.office.trim() || form.website.trim());

  const save = (e: FormEvent) => {
    e.preventDefault();
    setTouched(true);
    if (!websiteOk) return;
    void saver.run(
      () =>
        onSave({
          phone: form.phone.trim() || null,
          office: form.office.trim() || null,
          website: form.website.trim() || null,
          contactPublic: contact.contactPublic,
        }),
      async () => {
        toast.success(t("contactSaved"));
        await onSaved();
      },
    );
  };

  return (
    <Card>
      <form onSubmit={save} noValidate>
        <CardHeader>
          <div className="flex items-start gap-3">
            <span className="mt-0.5 flex size-8 shrink-0 items-center justify-center rounded-md bg-accent-soft text-accent">
              <Phone className="size-4" aria-hidden="true" />
            </span>
            <div className="flex flex-col gap-1">
              <CardTitle>{t("contactTitle")}</CardTitle>
              <CardDescription>{t("contactDescription")}</CardDescription>
            </div>
          </div>
        </CardHeader>
        <CardContent className="flex flex-col gap-5">
          {saver.error ? <Callout variant="danger">{saver.error}</Callout> : null}
          <div className="grid gap-5 sm:grid-cols-2">
            <FormField label={t("phone")} hint={t("phoneHint")}>
              {(p) => (
                <Input
                  {...p}
                  type="tel"
                  autoComplete="tel"
                  maxLength={50}
                  value={form.phone}
                  onChange={(e) => setForm({ ...form, phone: e.target.value })}
                />
              )}
            </FormField>
            <FormField label={t("office")} hint={t("officeHint")}>
              {(p) => <Input {...p} maxLength={200} value={form.office} onChange={(e) => setForm({ ...form, office: e.target.value })} />}
            </FormField>
          </div>
          <FormField label={t("website")} hint={t("websiteHint")} error={touched && !websiteOk ? vm("url") : undefined}>
            {(p) => (
              <Input
                {...p}
                type="url"
                inputMode="url"
                spellCheck={false}
                maxLength={500}
                placeholder="https://"
                value={form.website}
                onChange={(e) => setForm({ ...form, website: e.target.value })}
              />
            )}
          </FormField>
          {/* Whether the details are public is set in the visibility card (M7). */}
          <p className="text-xs leading-5 text-muted">{contact.contactPublic ? t("contactPublicOn") : t("contactPublicOff")}</p>
          {contact.contactPublic && !hasAny ? <Callout variant="info">{t("contactPublicEmpty")}</Callout> : null}
        </CardContent>
        <CardFooter className="justify-end">
          <Button type="submit" loading={saver.pending} disabled={!dirty}>
            {tc("save")}
          </Button>
        </CardFooter>
      </form>
    </Card>
  );
}

/* ---------------------------------------------------------------- employment history (Ş3) */

type EmploymentForm = {
  department: string;
  dutyCategory: string;
  institutionType: string;
  description: string;
  universityStaff: "" | "yes" | "no";
  employerName: string;
  employerRor: string;
  countryCode: string;
  positionTitle: string;
  sectorCode: string;
  startYear: string;
  startMonth: string;
  endYear: string;
  endMonth: string;
};

const EMPTY_EMPLOYMENT: EmploymentForm = {
  department: "",
  dutyCategory: "",
  institutionType: "",
  description: "",
  universityStaff: "",
  employerName: "",
  employerRor: "",
  countryCode: "",
  positionTitle: "",
  sectorCode: "",
  startYear: "",
  startMonth: "",
  endYear: "",
  endMonth: "",
};

function toEmploymentForm(e: Employment): EmploymentForm {
  return {
    department: e.department ?? "",
    dutyCategory: e.dutyCategory ?? "",
    institutionType: e.institutionType ?? "",
    description: e.description ?? "",
    universityStaff: e.universityStaff === true ? "yes" : e.universityStaff === false ? "no" : "",
    employerName: e.employerName,
    employerRor: e.employerRor ?? "",
    countryCode: e.countryCode ?? "",
    positionTitle: e.positionTitle ?? "",
    sectorCode: e.sectorCode ?? "",
    startYear: e.startYear ? String(e.startYear) : "",
    startMonth: e.startMonth ? String(e.startMonth) : "",
    endYear: e.endYear ? String(e.endYear) : "",
    endMonth: e.endMonth ? String(e.endMonth) : "",
  };
}

export interface EmploymentSectionProps {
  items: readonly Employment[];
  onSave: (id: Uuid | null, input: EmploymentInput) => Promise<unknown>;
  onRemove: (id: Uuid) => Promise<unknown>;
  onChanged: () => Promise<void> | void;
}

export function EmploymentSection({ items, onSave, onRemove, onChanged }: EmploymentSectionProps) {
  const t = useTranslations("cvProfile");
  const vm = useValidationMessage();
  const period = useEmploymentPeriod();
  const months = useMonthOptions();
  const sectorLabel = useRefLabel("employment_sector");
  const countryLabel = useRefLabel("country");
  const dutyLabel = useRefLabel("duty_category");
  const institutionTypeLabel = useRefLabel("institution_type");
  const saver = useSaver();
  const [editing, setEditing] = useState<Uuid | "new" | null>(null);
  const [removing, setRemoving] = useState<Employment | null>(null);
  const [form, setForm] = useState<EmploymentForm>(EMPTY_EMPLOYMENT);
  const [touched, setTouched] = useState(false);

  const startYear = parseYear(form.startYear);
  const endYear = parseYear(form.endYear);
  const startYearOk = !Number.isNaN(startYear);
  const endYearOk = !Number.isNaN(endYear);
  const startMonthOk = !form.startMonth || startYear !== null;
  const endMonthOk = !form.endMonth || endYear !== null;
  const orderOk =
    !startYear ||
    !endYear ||
    Number.isNaN(startYear) ||
    Number.isNaN(endYear) ||
    endYear * 100 + Number(form.endMonth || 12) >= startYear * 100 + Number(form.startMonth || 1);
  const rorOk = form.employerRor.trim() === "" || ROR_PATTERN.test(form.employerRor.trim());
  const valid = !!form.employerName.trim() && startYearOk && endYearOk && startMonthOk && endMonthOk && orderOk && rorOk;

  // Newest first; entries without a start year at the end.
  const sorted = [...items].sort(
    (a, b) => (b.startYear ?? -1) * 100 + (b.startMonth ?? 0) - ((a.startYear ?? -1) * 100 + (a.startMonth ?? 0)),
  );

  const open = (e: Employment | null) => {
    setForm(e ? toEmploymentForm(e) : EMPTY_EMPLOYMENT);
    setTouched(false);
    saver.setError(null);
    setEditing(e ? e.id : "new");
  };

  /** After a 409 stale_version: close the form and load the stored entries (the user re-applies the edit). */
  const reloadAfterConflict = async () => {
    saver.setError(null);
    setEditing(null);
    await onChanged();
    toast.info(t("reloadedEntry"));
  };

  const submit = () => {
    setTouched(true);
    if (!valid || editing === null) return;
    void saver.run(
      () =>
        onSave(editing === "new" ? null : editing, {
          ...(editing === "new" ? {} : { version: items.find((i) => i.id === editing)?.version }),
          employerName: form.employerName.trim(),
          employerRor: form.employerRor.trim() || null,
          countryCode: form.countryCode || null,
          positionTitle: form.positionTitle.trim() || null,
          sectorCode: form.sectorCode || null,
          startYear,
          startMonth: form.startMonth ? Number(form.startMonth) : null,
          endYear,
          endMonth: form.endMonth ? Number(form.endMonth) : null,
          department: form.department.trim() || null,
          dutyCategory: form.dutyCategory || null,
          institutionType: form.institutionType || null,
          description: form.description.trim() || null,
          universityStaff: form.universityStaff === "" ? null : form.universityStaff === "yes",
        }),
      async () => {
        toast.success(t("employmentSaved"));
        setEditing(null);
        await onChanged();
      },
    );
  };

  const monthSelect = (value: string, onChange: (v: string) => void, p: FieldControlProps, label: string) => (
    <Select<string>
      {...p}
      aria-label={label}
      value={value || "none"}
      onValueChange={(v) => onChange(v === "none" ? "" : v)}
      options={[{ value: "none", label: t("monthUnknown") }, ...months]}
    />
  );

  return (
    <SectionCard
      icon={Briefcase}
      title={t("employmentTitle")}
      description={t("employmentDescription")}
      action={
        editing === null ? (
          <Button size="sm" onClick={() => open(null)}>
            <Plus aria-hidden="true" />
            {t("addEmployment")}
          </Button>
        ) : null
      }
    >
      {sorted.length === 0 ? (
        <EmptyState icon={Briefcase} title={t("noEmployment")} description={t("noEmploymentBody")} className="py-6" />
      ) : (
        <ol className="flex flex-col divide-y divide-border rounded-md border border-border">
          {sorted.map((e) => (
            <li key={e.id} className="flex flex-col gap-2 p-4 sm:flex-row sm:items-start sm:justify-between">
              <div className="flex min-w-0 flex-col gap-1">
                <p className="font-medium">{e.positionTitle || t("positionUnknown")}</p>
                <p className="text-sm break-words">
                  {e.employerName}
                  {e.department ? <span>{` · ${e.department}`}</span> : null}
                  {e.countryCode ? <span className="text-muted">{` · ${countryLabel(e.countryCode)}`}</span> : null}
                </p>
                <div className="flex flex-wrap items-center gap-2 text-sm text-muted">
                  <span>{period(e)}</span>
                  {e.sectorCode ? <Badge variant="outline">{sectorLabel(e.sectorCode)}</Badge> : null}
                  {e.institutionType ? <Badge variant="outline">{institutionTypeLabel(e.institutionType)}</Badge> : null}
                  {e.dutyCategory ? <Badge variant="outline">{dutyLabel(e.dutyCategory)}</Badge> : null}
                  {e.universityStaff === true ? <Badge variant="outline">{t("universityStaffYes")}</Badge> : null}
                  {e.employerRor ? <span className="font-mono text-xs break-all">{e.employerRor}</span> : null}
                </div>
                {e.description ? <p className="text-sm whitespace-pre-line break-words text-muted">{e.description}</p> : null}
              </div>
              <div className="flex shrink-0 gap-1">
                <Button variant="ghost" size="icon-sm" aria-label={t("editItem", { name: e.employerName })} onClick={() => open(e)}>
                  <Pencil aria-hidden="true" />
                </Button>
                <Button variant="ghost" size="icon-sm" aria-label={t("removeItem", { name: e.employerName })} onClick={() => setRemoving(e)}>
                  <Trash2 aria-hidden="true" />
                </Button>
              </div>
            </li>
          ))}
        </ol>
      )}

      {editing !== null ? (
        <InlineForm
          title={editing === "new" ? t("addEmployment") : t("editEmployment")}
          error={saver.error}
          pending={saver.pending}
          onReload={saver.stale ? () => void reloadAfterConflict() : undefined}
          onSubmit={submit}
          onCancel={() => setEditing(null)}
        >
          <div className="grid gap-5 sm:grid-cols-2">
            <FormField label={t("employer")} required error={touched && !form.employerName.trim() ? vm("required") : undefined}>
              {(p) => (
                <Input {...p} maxLength={300} value={form.employerName} onChange={(e) => setForm({ ...form, employerName: e.target.value })} />
              )}
            </FormField>
            <FormField label={t("position")} hint={t("positionHint")}>
              {(p) => (
                <Input {...p} maxLength={300} value={form.positionTitle} onChange={(e) => setForm({ ...form, positionTitle: e.target.value })} />
              )}
            </FormField>
            <FormField label={t("employerRor")} hint={t("employerRorHint")} error={touched && !rorOk ? vm("rorId") : undefined}>
              {(p) => (
                <Input
                  {...p}
                  maxLength={64}
                  spellCheck={false}
                  className="font-mono"
                  value={form.employerRor}
                  onChange={(e) => setForm({ ...form, employerRor: e.target.value })}
                />
              )}
            </FormField>
            <FormField label={t("country")}>
              {(p) => <RefSelect {...p} list="country" clearable value={form.countryCode || null} onChange={(v) => setForm({ ...form, countryCode: v ?? "" })} />}
            </FormField>
            <FormField label={t("department")}>
              {(p) => <Input {...p} maxLength={300} value={form.department} onChange={(e) => setForm({ ...form, department: e.target.value })} />}
            </FormField>
            <FormField label={t("sector")}>
              {(p) => (
                <RefSelect {...p} list="employment_sector" clearable value={form.sectorCode || null} onChange={(v) => setForm({ ...form, sectorCode: v ?? "" })} />
              )}
            </FormField>
            <FormField label={t("institutionType")}>
              {(p) => (
                <RefSelect
                  {...p}
                  list="institution_type"
                  clearable
                  value={form.institutionType || null}
                  onChange={(v) => setForm({ ...form, institutionType: v ?? "" })}
                />
              )}
            </FormField>
            <FormField label={t("dutyCategory")}>
              {(p) => (
                <RefSelect {...p} list="duty_category" clearable value={form.dutyCategory || null} onChange={(v) => setForm({ ...form, dutyCategory: v ?? "" })} />
              )}
            </FormField>
            <FormField label={t("universityStaff")}>
              {(p) => (
                <Select<"none" | "yes" | "no">
                  {...p}
                  value={form.universityStaff || "none"}
                  onValueChange={(v) => setForm({ ...form, universityStaff: v === "none" ? "" : v })}
                  options={[
                    { value: "none", label: t("universityStaffUnknown") },
                    { value: "yes", label: t("universityStaffYes") },
                    { value: "no", label: t("universityStaffNo") },
                  ]}
                />
              )}
            </FormField>
            <FormField label={t("description")} hint={t("descriptionHint")} className="sm:col-span-2">
              {(p) => (
                <Textarea {...p} rows={3} maxLength={4000} value={form.description} onChange={(e) => setForm({ ...form, description: e.target.value })} />
              )}
            </FormField>
          </div>
          <fieldset className="flex flex-col gap-3">
            <legend className="mb-1 text-sm font-medium">{t("periodLegend")}</legend>
            <p className="text-xs text-muted">{t("periodHint")}</p>
            <div className="grid gap-5 sm:grid-cols-2 xl:grid-cols-4">
              <FormField label={t("startYear")} error={touched && !startYearOk ? vm("invalid") : undefined}>
                {(p) => (
                  <Input {...p} inputMode="numeric" maxLength={4} value={form.startYear} onChange={(e) => setForm({ ...form, startYear: e.target.value })} />
                )}
              </FormField>
              <FormField label={t("startMonth")} error={touched && !startMonthOk ? t("monthNeedsYear") : undefined}>
                {(p) => monthSelect(form.startMonth, (v) => setForm({ ...form, startMonth: v }), p, t("startMonth"))}
              </FormField>
              <FormField
                label={t("endYear")}
                hint={t("endYearHint")}
                error={touched && !endYearOk ? vm("invalid") : touched && !orderOk ? vm("dateOrder") : undefined}
              >
                {(p) => (
                  <Input {...p} inputMode="numeric" maxLength={4} value={form.endYear} onChange={(e) => setForm({ ...form, endYear: e.target.value })} />
                )}
              </FormField>
              <FormField label={t("endMonth")} error={touched && !endMonthOk ? t("monthNeedsYear") : undefined}>
                {(p) => monthSelect(form.endMonth, (v) => setForm({ ...form, endMonth: v }), p, t("endMonth"))}
              </FormField>
            </div>
          </fieldset>
        </InlineForm>
      ) : null}

      <ConfirmDialog
        open={!!removing}
        onOpenChange={(o) => !o && setRemoving(null)}
        title={t("removeEmploymentTitle")}
        description={removing ? t("removeEmploymentDescription", { name: removing.employerName }) : ""}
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

/* ---------------------------------------------------------------- language skills (Ş5) */

/** CEFR level with its descriptor available to assistive technology and on hover. */
export function CefrLevelTag({ level }: { level: CefrLevel | null }) {
  const t = useTranslations("cvProfile");
  if (!level) return <span className="text-muted">{t("levelNotSet")}</span>;
  return (
    <abbr title={t(`cefr.${level}`)} className="font-mono font-semibold no-underline">
      {level}
      <span className="sr-only">{` (${t(`cefr.${level}`)})`}</span>
    </abbr>
  );
}

function CefrGrid({ skill }: { skill: LanguageSkill }) {
  const t = useTranslations("cvProfile");
  return (
    <dl className="grid grid-cols-2 gap-x-6 gap-y-1 text-sm sm:grid-cols-4">
      {LANGUAGE_SKILLS.map((k) => (
        <div key={k} className="flex items-baseline justify-between gap-2 sm:flex-col sm:items-start sm:gap-0">
          <dt className="text-xs text-muted">{t(`skills.${k}`)}</dt>
          <dd>
            <CefrLevelTag level={isCefr(skill[k]) ? skill[k] : null} />
          </dd>
        </div>
      ))}
    </dl>
  );
}

type LanguageForm = {
  languageCode: string;
  nativeSpeaker: boolean;
  reading: string;
  writing: string;
  speaking: string;
  listening: string;
  examCode: string;
  examScore: string;
  examDate: string;
  examPeriod: string;
};

const EMPTY_LANGUAGE: LanguageForm = {
  languageCode: "",
  nativeSpeaker: false,
  reading: "",
  writing: "",
  speaking: "",
  listening: "",
  examCode: "",
  examScore: "",
  examDate: "",
  examPeriod: "",
};

function toLanguageForm(l: LanguageSkill): LanguageForm {
  return {
    languageCode: l.languageCode,
    nativeSpeaker: l.nativeSpeaker,
    reading: l.reading ?? "",
    writing: l.writing ?? "",
    speaking: l.speaking ?? "",
    listening: l.listening ?? "",
    examCode: l.examCode ?? "",
    examScore: l.examScore ?? "",
    examDate: l.examDate ?? "",
    examPeriod: l.examPeriod ?? "",
  };
}

function cefrOrNull(v: string): CefrLevel | null {
  return isCefr(v) ? v : null;
}

export interface LanguagesSectionProps {
  items: readonly LanguageSkill[];
  onSave: (id: Uuid | null, input: LanguageInput) => Promise<unknown>;
  onRemove: (id: Uuid) => Promise<unknown>;
  onChanged: () => Promise<void> | void;
}

export function LanguagesSection({ items, onSave, onRemove, onChanged }: LanguagesSectionProps) {
  const t = useTranslations("cvProfile");
  const vm = useValidationMessage();
  const localDate = useLocalDate();
  const languageLabel = useRefLabel("language");
  const examLabel = useRefLabel("language_exam");
  const saver = useSaver();
  const nativeId = useId();
  const [editing, setEditing] = useState<Uuid | "new" | null>(null);
  const [removing, setRemoving] = useState<LanguageSkill | null>(null);
  const [form, setForm] = useState<LanguageForm>(EMPTY_LANGUAGE);
  const [touched, setTouched] = useState(false);
  const examOk = !!form.examCode || (!form.examScore.trim() && !form.examDate && !form.examPeriod.trim());
  const taken = items.filter((l) => l.id !== editing).map((l) => l.languageCode);
  const valid = !!form.languageCode && examOk;

  const sorted = [...items].sort((a, b) => Number(b.nativeSpeaker) - Number(a.nativeSpeaker));

  const open = (l: LanguageSkill | null) => {
    setForm(l ? toLanguageForm(l) : EMPTY_LANGUAGE);
    setTouched(false);
    saver.setError(null);
    setEditing(l ? l.id : "new");
  };

  /** After a 409 stale_version: close the form and load the stored entries (the user re-applies the edit). */
  const reloadAfterConflict = async () => {
    saver.setError(null);
    setEditing(null);
    await onChanged();
    toast.info(t("reloadedEntry"));
  };

  const submit = () => {
    setTouched(true);
    if (!valid || editing === null) return;
    void saver.run(
      () =>
        onSave(editing === "new" ? null : editing, {
          ...(editing === "new" ? {} : { version: items.find((i) => i.id === editing)?.version }),
          languageCode: form.languageCode,
          nativeSpeaker: form.nativeSpeaker,
          reading: cefrOrNull(form.reading),
          writing: cefrOrNull(form.writing),
          speaking: cefrOrNull(form.speaking),
          listening: cefrOrNull(form.listening),
          examCode: form.examCode || null,
          examScore: form.examCode ? form.examScore.trim() || null : null,
          examDate: form.examCode ? form.examDate || null : null,
          examPeriod: form.examCode ? form.examPeriod.trim() || null : null,
        }),
      async () => {
        toast.success(t("languageSaved"));
        setEditing(null);
        await onChanged();
      },
    );
  };

  const levelOptions = [
    { value: "none", label: t("levelNotSet") },
    ...CEFR_LEVELS.map((l) => ({ value: l, label: `${l} — ${t(`cefr.${l}`)}` })),
  ];

  return (
    <SectionCard
      icon={Languages}
      title={t("languagesTitle")}
      description={t("languagesDescription")}
      action={
        editing === null ? (
          <Button size="sm" onClick={() => open(null)}>
            <Plus aria-hidden="true" />
            {t("addLanguage")}
          </Button>
        ) : null
      }
    >
      {sorted.length === 0 ? (
        <EmptyState icon={Globe2} title={t("noLanguages")} description={t("noLanguagesBody")} className="py-6" />
      ) : (
        <ul className="flex flex-col divide-y divide-border rounded-md border border-border">
          {sorted.map((l) => (
            <li key={l.id} className="flex flex-col gap-3 p-4 sm:flex-row sm:items-start sm:justify-between">
              <div className="flex min-w-0 flex-1 flex-col gap-2">
                <div className="flex flex-wrap items-center gap-2">
                  <span className="font-medium">{languageLabel(l.languageCode)}</span>
                  {l.nativeSpeaker ? <Badge variant="accent">{t("native")}</Badge> : null}
                </div>
                {!l.nativeSpeaker || LANGUAGE_SKILLS.some((k) => l[k]) ? <CefrGrid skill={l} /> : null}
                {l.examCode ? (
                  <p className="text-sm text-muted">
                    {[
                      examLabel(l.examCode),
                      l.examScore ? t("score", { score: l.examScore }) : null,
                      l.examPeriod || null,
                      l.examDate ? localDate(l.examDate) : null,
                    ]
                      .filter(Boolean)
                      .join(" · ")}
                  </p>
                ) : null}
              </div>
              <div className="flex shrink-0 gap-1">
                <Button variant="ghost" size="icon-sm" aria-label={t("editItem", { name: languageLabel(l.languageCode) })} onClick={() => open(l)}>
                  <Pencil aria-hidden="true" />
                </Button>
                <Button
                  variant="ghost"
                  size="icon-sm"
                  aria-label={t("removeItem", { name: languageLabel(l.languageCode) })}
                  onClick={() => setRemoving(l)}
                >
                  <Trash2 aria-hidden="true" />
                </Button>
              </div>
            </li>
          ))}
        </ul>
      )}
      <p className="text-xs leading-5 text-muted">{t("cefrNote")}</p>

      {editing !== null ? (
        <InlineForm
          title={editing === "new" ? t("addLanguage") : t("editLanguage")}
          error={saver.error}
          pending={saver.pending}
          onReload={saver.stale ? () => void reloadAfterConflict() : undefined}
          onSubmit={submit}
          onCancel={() => setEditing(null)}
        >
          <div className="grid gap-5 sm:grid-cols-2 sm:items-end">
            <FormField label={t("language")} required error={touched && !form.languageCode ? vm("required") : undefined}>
              {(p) => (
                <RefSelect {...p} list="language" exclude={taken} value={form.languageCode || null} onChange={(v) => setForm({ ...form, languageCode: v ?? "" })} />
              )}
            </FormField>
            <div className="flex items-center gap-3 pb-2">
              <Switch id={nativeId} checked={form.nativeSpeaker} onCheckedChange={(v) => setForm({ ...form, nativeSpeaker: v })} />
              <Label htmlFor={nativeId}>{t("nativeLabel")}</Label>
            </div>
          </div>
          <fieldset className="flex flex-col gap-3">
            <legend className="mb-1 text-sm font-medium">{t("selfAssessment")}</legend>
            <p className="text-xs text-muted">{t("selfAssessmentHint")}</p>
            <div className="grid gap-5 sm:grid-cols-2 lg:grid-cols-4">
              {LANGUAGE_SKILLS.map((k: LanguageSkillKind) => (
                <FormField key={k} label={t(`skills.${k}`)}>
                  {(p) => (
                    <Select<string>
                      {...p}
                      value={form[k] || "none"}
                      onValueChange={(v) => setForm({ ...form, [k]: v === "none" ? "" : v })}
                      options={levelOptions}
                    />
                  )}
                </FormField>
              ))}
            </div>
          </fieldset>
          <fieldset className="flex flex-col gap-3">
            <legend className="mb-1 text-sm font-medium">{t("examLegend")}</legend>
            <div className="grid gap-5 sm:grid-cols-2 lg:grid-cols-4">
              <FormField label={t("exam")}>
                {(p) => <RefSelect {...p} list="language_exam" clearable value={form.examCode || null} onChange={(v) => setForm({ ...form, examCode: v ?? "" })} />}
              </FormField>
              <FormField label={t("examScore")} error={touched && !examOk ? t("examRequired") : undefined}>
                {(p) => (
                  <Input
                    {...p}
                    maxLength={32}
                    disabled={!form.examCode}
                    value={form.examScore}
                    onChange={(e) => setForm({ ...form, examScore: e.target.value })}
                  />
                )}
              </FormField>
              <FormField label={t("examPeriod")} hint={t("examPeriodHint")}>
                {(p) => (
                  <Input
                    {...p}
                    maxLength={64}
                    disabled={!form.examCode}
                    value={form.examPeriod}
                    onChange={(e) => setForm({ ...form, examPeriod: e.target.value })}
                  />
                )}
              </FormField>
              <FormField label={t("examDate")}>
                {(p) => (
                  <Input {...p} type="date" disabled={!form.examCode} value={form.examDate} onChange={(e) => setForm({ ...form, examDate: e.target.value })} />
                )}
              </FormField>
            </div>
          </fieldset>
        </InlineForm>
      ) : null}

      <ConfirmDialog
        open={!!removing}
        onOpenChange={(o) => !o && setRemoving(null)}
        title={t("removeLanguageTitle")}
        description={removing ? t("removeLanguageDescription", { name: languageLabel(removing.languageCode) }) : ""}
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
