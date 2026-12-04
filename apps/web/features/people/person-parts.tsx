"use client";

import { Award, Briefcase, CalendarX2, ExternalLink, Fingerprint, GraduationCap, Pencil, Plus, Trash2 } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState, type FormEvent, type ReactNode } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { EmptyState } from "@/components/ui/empty-state";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Switch } from "@/components/ui/switch";
import { toast } from "@/components/ui/toast";
import { UnitPicker } from "@/features/org/unit-picker";
import { useUnitNames } from "@/features/org/units";
import { RefSelect, useRefLabel } from "@/features/reference/ref-options";
import { peopleApi } from "@/lib/api/endpoints";
import type { Degree, PersonDetail } from "@/lib/api/types";
import { safeHttpUrl } from "@/lib/safe-url";
import { useLocalDate } from "@/lib/use-format";
import { useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { todayIso } from "@/lib/utils";
import { useRefreshPerson } from "./person-query";

/* ---------------------------------------------------------------- shared layout */

function PartCard({
  title,
  description,
  action,
  children,
}: {
  title: ReactNode;
  description?: ReactNode;
  action?: ReactNode;
  children: ReactNode;
}) {
  return (
    <Card>
      <CardHeader className="sm:flex-row sm:items-start sm:justify-between sm:gap-4">
        <div className="flex flex-col gap-1">
          <CardTitle>{title}</CardTitle>
          {description ? <CardDescription>{description}</CardDescription> : null}
        </div>
        {action ? <div className="shrink-0">{action}</div> : null}
      </CardHeader>
      <CardContent className="flex flex-col gap-5">{children}</CardContent>
    </Card>
  );
}

function PartList({ children }: { children: ReactNode }) {
  return <ul className="flex flex-col divide-y divide-border rounded-md border border-border">{children}</ul>;
}

function PartRow({ title, meta, badges, actions }: { title: ReactNode; meta?: ReactNode; badges?: ReactNode; actions?: ReactNode }) {
  return (
    <li className="flex flex-col gap-2 p-4 sm:flex-row sm:items-start sm:justify-between">
      <div className="flex min-w-0 flex-col gap-1">
        <div className="flex flex-wrap items-center gap-2">
          <span className="font-medium">{title}</span>
          {badges}
        </div>
        {meta ? <p className="text-sm text-muted">{meta}</p> : null}
      </div>
      {actions ? <div className="flex shrink-0 gap-1">{actions}</div> : null}
    </li>
  );
}

function AddForm({
  title,
  onSubmit,
  pending,
  error,
  onCancel,
  children,
  submitLabel,
}: {
  title: ReactNode;
  onSubmit: () => Promise<void>;
  pending: boolean;
  error: string | null;
  onCancel: () => void;
  children: ReactNode;
  submitLabel?: ReactNode;
}) {
  const tc = useTranslations("common");
  const submit = (e: FormEvent) => {
    e.preventDefault();
    void onSubmit();
  };
  return (
    <form onSubmit={submit} noValidate className="flex flex-col gap-5 rounded-md border border-border bg-surface-2/50 p-4 sm:p-5">
      <h3 className="font-serif text-base font-semibold">{title}</h3>
      {error ? <Callout variant="danger">{error}</Callout> : null}
      {children}
      <div className="flex flex-col-reverse gap-2 sm:flex-row sm:justify-end">
        <Button variant="secondary" onClick={onCancel}>
          {tc("cancel")}
        </Button>
        <Button type="submit" loading={pending}>
          {submitLabel ?? tc("save")}
        </Button>
      </div>
    </form>
  );
}

/** Runs an action with pending/error state and a refresh of the person afterwards. */
function useAction(personId: string) {
  const problem = useProblemMessage();
  const refresh = useRefreshPerson(personId);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const run = async (fn: () => Promise<unknown>, done: () => void) => {
    setPending(true);
    setError(null);
    try {
      await fn();
      done();
      await refresh();
    } catch (e) {
      setError(problem(e));
    } finally {
      setPending(false);
    }
  };
  return { pending, error, setError, run, refresh };
}

function period(localDate: (iso: string | null) => string, start: string, end: string | null, open: string) {
  return `${localDate(start)} – ${end ? localDate(end) : open}`;
}

/** End-with-last-day confirmation shared by affiliations and appointments. */
function EndDialog({
  open,
  onOpenChange,
  title,
  description,
  onConfirm,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: string;
  description: string;
  onConfirm: (lastDay: string) => Promise<void>;
}) {
  const t = useTranslations("people");
  const id = useId();
  const [lastDay, setLastDay] = useState(todayIso);
  return (
    <ConfirmDialog
      open={open}
      onOpenChange={(o) => {
        if (o) setLastDay(todayIso());
        onOpenChange(o);
      }}
      title={title}
      description={description}
      confirmLabel={t("end")}
      destructive
      confirmDisabled={!lastDay}
      onConfirm={() => onConfirm(lastDay)}
    >
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={id} required>
          {t("lastDay")}
        </Label>
        <Input id={id} type="date" value={lastDay} onChange={(e) => setLastDay(e.target.value)} />
      </div>
    </ConfirmDialog>
  );
}

/* ---------------------------------------------------------------- affiliations */

export function AffiliationsTab({ person }: { person: PersonDetail }) {
  const t = useTranslations("people");
  const vm = useValidationMessage();
  const localDate = useLocalDate();
  const { path } = useUnitNames();
  const positionLabel = useRefLabel("staff_position");
  const employmentTypeLabel = useRefLabel("employment_type");
  const action = useAction(person.id);
  const primaryId = useId();
  const estimatedId = useId();
  const [adding, setAdding] = useState(false);
  const [ending, setEnding] = useState<string | null>(null);
  const [form, setForm] = useState({
    unitId: "",
    staffPosition: "",
    primary: false,
    fte: "100",
    start: todayIso(),
    end: "",
    estimated: false,
    employmentType: "",
    specialty: "",
  });
  const [touched, setTouched] = useState(false);
  const today = todayIso();
  const sorted = [...person.affiliations].sort((a, b) => b.startDate.localeCompare(a.startDate));
  const fteOk = /^\d{1,3}$/.test(form.fte) && Number(form.fte) >= 1 && Number(form.fte) <= 100;
  const orderOk = !form.end || form.end >= form.start;

  const submit = async () => {
    setTouched(true);
    if (!form.unitId || !form.staffPosition || !form.start || !fteOk || !orderOk) return;
    await action.run(
      () =>
        peopleApi.addAffiliation(person.id, {
          unitId: form.unitId,
          staffPosition: form.staffPosition,
          primary: form.primary,
          ftePercent: Number(form.fte),
          startDate: form.start,
          endDate: form.end || null,
          startDateEstimated: form.estimated,
          employmentType: form.employmentType || null,
          specialty: form.specialty.trim() || null,
        }),
      () => {
        toast.success(t("affiliationAdded"));
        setAdding(false);
        setTouched(false);
        setForm({
          unitId: "",
          staffPosition: "",
          primary: false,
          fte: "100",
          start: todayIso(),
          end: "",
          estimated: false,
          employmentType: "",
          specialty: "",
        });
      },
    );
  };

  const endingItem = person.affiliations.find((a) => a.id === ending);

  return (
    <PartCard
      title={t("tabs.affiliations")}
      description={t("affiliationsDescription")}
      action={
        !adding ? (
          <Button size="sm" onClick={() => setAdding(true)}>
            <Plus aria-hidden="true" />
            {t("addAffiliation")}
          </Button>
        ) : null
      }
    >
      {sorted.length === 0 ? (
        <EmptyState icon={Briefcase} title={t("noAffiliations")} className="py-6" />
      ) : (
        <PartList>
          {sorted.map((a) => {
            const ended = !!a.endDate && a.endDate < today;
            return (
              <PartRow
                key={a.id}
                title={path(a.unitId) || a.unitId}
                badges={
                  <>
                    <Badge variant="accent">{positionLabel(a.staffPosition)}</Badge>
                    {a.employmentType ? <Badge variant="outline">{employmentTypeLabel(a.employmentType)}</Badge> : null}
                    {a.primary ? <Badge variant="success">{t("primary")}</Badge> : null}
                    {ended ? <Badge variant="outline">{t("ended")}</Badge> : null}
                    {a.startDateEstimated ? (
                      <Badge variant="warning" title={t("startEstimatedHint")}>
                        {t("startEstimated")}
                      </Badge>
                    ) : null}
                  </>
                }
                meta={[period(localDate, a.startDate, a.endDate, t("ongoing")), t("fte", { value: a.ftePercent }), a.specialty]
                  .filter(Boolean)
                  .join(" · ")}
                actions={
                  !ended ? (
                    <Button variant="secondary" size="sm" onClick={() => setEnding(a.id)}>
                      <CalendarX2 aria-hidden="true" />
                      {t("end")}
                    </Button>
                  ) : null
                }
              />
            );
          })}
        </PartList>
      )}
      {adding ? (
        <AddForm
          title={t("addAffiliation")}
          onSubmit={submit}
          pending={action.pending}
          error={action.error}
          onCancel={() => {
            setAdding(false);
            action.setError(null);
          }}
        >
          <FormField label={t("unit")} required error={touched && !form.unitId ? vm("required") : undefined}>
            {(p) => <UnitPicker {...p} value={form.unitId || null} onChange={(v) => setForm({ ...form, unitId: v ?? "" })} />}
          </FormField>
          <div className="grid gap-5 sm:grid-cols-2">
            <FormField label={t("staffPosition")} required error={touched && !form.staffPosition ? vm("required") : undefined}>
              {(p) => (
                <RefSelect
                  {...p}
                  list="staff_position"
                  value={form.staffPosition || null}
                  onChange={(v) => setForm({ ...form, staffPosition: v ?? "" })}
                />
              )}
            </FormField>
            <FormField label={t("ftePercent")} required error={touched && !fteOk ? vm("invalid") : undefined}>
              {(p) => <Input {...p} inputMode="numeric" value={form.fte} onChange={(e) => setForm({ ...form, fte: e.target.value })} />}
            </FormField>
            <FormField label={t("startDate")} required error={touched && !form.start ? vm("required") : undefined}>
              {(p) => <Input {...p} type="date" value={form.start} onChange={(e) => setForm({ ...form, start: e.target.value })} />}
            </FormField>
            <FormField label={t("endDate")} error={touched && !orderOk ? vm("dateOrder") : undefined}>
              {(p) => <Input {...p} type="date" value={form.end} onChange={(e) => setForm({ ...form, end: e.target.value })} />}
            </FormField>
            <FormField label={t("employmentType")}>
              {(p) => (
                <RefSelect
                  {...p}
                  list="employment_type"
                  clearable
                  value={form.employmentType || null}
                  onChange={(v) => setForm({ ...form, employmentType: v ?? "" })}
                />
              )}
            </FormField>
            <FormField label={t("specialty")} hint={t("specialtyHint")}>
              {(p) => <Input {...p} maxLength={300} value={form.specialty} onChange={(e) => setForm({ ...form, specialty: e.target.value })} />}
            </FormField>
          </div>
          <div className="flex items-center gap-3">
            <Switch id={primaryId} checked={form.primary} onCheckedChange={(v) => setForm({ ...form, primary: v })} />
            <Label htmlFor={primaryId}>{t("primaryAffiliation")}</Label>
          </div>
          <div className="flex items-start gap-3">
            <Switch
              id={estimatedId}
              checked={form.estimated}
              onCheckedChange={(v) => setForm({ ...form, estimated: v })}
              aria-describedby={`${estimatedId}-hint`}
            />
            <div className="flex flex-col gap-0.5">
              <Label htmlFor={estimatedId}>{t("startEstimatedLabel")}</Label>
              <p id={`${estimatedId}-hint`} className="text-xs text-muted">
                {t("startEstimatedHint")}
              </p>
            </div>
          </div>
        </AddForm>
      ) : null}
      <EndDialog
        open={!!endingItem}
        onOpenChange={(o) => !o && setEnding(null)}
        title={t("endAffiliationTitle")}
        description={endingItem ? t("endAffiliationDescription", { unit: path(endingItem.unitId) }) : ""}
        onConfirm={async (lastDay) => {
          if (!endingItem) return;
          await peopleApi.endAffiliation(person.id, endingItem.id, lastDay);
          toast.success(t("affiliationEnded"));
          await action.refresh();
        }}
      />
    </PartCard>
  );
}

/* ---------------------------------------------------------------- academic titles */

export function TitlesTab({ person }: { person: PersonDetail }) {
  const t = useTranslations("people");
  const vm = useValidationMessage();
  const localDate = useLocalDate();
  const titleLabel = useRefLabel("academic_title");
  const action = useAction(person.id);
  const [adding, setAdding] = useState(false);
  const [removing, setRemoving] = useState<string | null>(null);
  const [form, setForm] = useState({ titleCode: "", conferredOn: "", field: "" });
  const [touched, setTouched] = useState(false);
  // Dated titles newest first; undated ones (date unknown) after them.
  const sorted = [...person.titles].sort((a, b) => (b.conferredOn ?? "").localeCompare(a.conferredOn ?? ""));
  const removingItem = person.titles.find((x) => x.id === removing);

  const submit = async () => {
    setTouched(true);
    if (!form.titleCode) return;
    await action.run(
      () =>
        peopleApi.addTitle(person.id, {
          titleCode: form.titleCode,
          conferredOn: form.conferredOn || null,
          field: form.field.trim() || null,
        }),
      () => {
        toast.success(t("titleAdded"));
        setAdding(false);
        setTouched(false);
        setForm({ titleCode: "", conferredOn: "", field: "" });
      },
    );
  };

  return (
    <PartCard
      title={t("tabs.titles")}
      description={t("titlesDescription")}
      action={
        !adding ? (
          <Button size="sm" onClick={() => setAdding(true)}>
            <Plus aria-hidden="true" />
            {t("addTitle")}
          </Button>
        ) : null
      }
    >
      {sorted.length === 0 ? (
        <EmptyState icon={Award} title={t("noTitles")} className="py-6" />
      ) : (
        <PartList>
          {sorted.map((x) => (
            <PartRow
              key={x.id}
              title={titleLabel(x.titleCode)}
              meta={[x.conferredOn ? localDate(x.conferredOn) : t("dateUnknown"), x.field].filter(Boolean).join(" · ")}
              actions={
                <Button variant="ghost" size="icon-sm" aria-label={t("removeItem", { name: titleLabel(x.titleCode) })} onClick={() => setRemoving(x.id)}>
                  <Trash2 aria-hidden="true" />
                </Button>
              }
            />
          ))}
        </PartList>
      )}
      {adding ? (
        <AddForm title={t("addTitle")} onSubmit={submit} pending={action.pending} error={action.error} onCancel={() => setAdding(false)}>
          <div className="grid gap-5 sm:grid-cols-2">
            <FormField label={t("academicTitle")} required error={touched && !form.titleCode ? vm("required") : undefined}>
              {(p) => (
                <RefSelect {...p} list="academic_title" value={form.titleCode || null} onChange={(v) => setForm({ ...form, titleCode: v ?? "" })} />
              )}
            </FormField>
            <FormField label={t("conferredOn")} hint={t("conferredOnHint")}>
              {(p) => (
                <Input {...p} type="date" value={form.conferredOn} onChange={(e) => setForm({ ...form, conferredOn: e.target.value })} />
              )}
            </FormField>
          </div>
          <FormField label={t("scientificField")} hint={t("scientificFieldHint")}>
            {(p) => <Input {...p} value={form.field} maxLength={300} onChange={(e) => setForm({ ...form, field: e.target.value })} />}
          </FormField>
        </AddForm>
      ) : null}
      <ConfirmDialog
        open={!!removingItem}
        onOpenChange={(o) => !o && setRemoving(null)}
        title={t("removeTitleTitle")}
        description={removingItem ? t("removeTitleDescription", { title: titleLabel(removingItem.titleCode) }) : ""}
        confirmLabel={t("remove")}
        destructive
        onConfirm={async () => {
          if (!removingItem) return;
          await peopleApi.removeTitle(person.id, removingItem.id);
          toast.success(t("removed"));
          await action.refresh();
        }}
      />
    </PartCard>
  );
}

/* ---------------------------------------------------------------- degrees */

type DegreeForm = {
  levelCode: string;
  field: string;
  institutionName: string;
  institutionRor: string;
  countryCode: string;
  year: string;
  thesisTitle: string;
  facultyName: string;
  departmentName: string;
  startYear: string;
  thesisStatus: string;
  supervisorName: string;
};

const EMPTY_DEGREE: DegreeForm = {
  levelCode: "",
  field: "",
  institutionName: "",
  institutionRor: "",
  countryCode: "",
  year: "",
  thesisTitle: "",
  facultyName: "",
  departmentName: "",
  startYear: "",
  thesisStatus: "",
  supervisorName: "",
};

function degreeForm(d: Degree): DegreeForm {
  return {
    levelCode: d.levelCode,
    field: d.field ?? "",
    institutionName: d.institutionName ?? "",
    institutionRor: d.institutionRor ?? "",
    countryCode: d.countryCode ?? "",
    year: d.year ? String(d.year) : "",
    thesisTitle: d.thesisTitle ?? "",
    facultyName: d.facultyName ?? "",
    departmentName: d.departmentName ?? "",
    startYear: d.startYear ? String(d.startYear) : "",
    thesisStatus: d.thesisStatus ?? "",
    supervisorName: d.supervisorName ?? "",
  };
}

export function DegreesTab({ person }: { person: PersonDetail }) {
  const t = useTranslations("people");
  const vm = useValidationMessage();
  const levelLabel = useRefLabel("degree_level");
  const countryLabel = useRefLabel("country");
  const action = useAction(person.id);
  const [editing, setEditing] = useState<string | "new" | null>(null);
  const [removing, setRemoving] = useState<string | null>(null);
  const [form, setForm] = useState<DegreeForm>(EMPTY_DEGREE);
  const [touched, setTouched] = useState(false);
  const yearOk = form.year === "" || (/^\d{4}$/.test(form.year) && Number(form.year) >= 1900 && Number(form.year) <= 2100);
  const startYearOk =
    form.startYear === "" || (/^\d{4}$/.test(form.startYear) && Number(form.startYear) >= 1900 && Number(form.startYear) <= 2200);
  const degreeOrderOk = !form.startYear || !form.year || !startYearOk || !yearOk || Number(form.year) >= Number(form.startYear);
  const thesisStatusLabel = useRefLabel("thesis_status");
  const sorted = [...person.degrees].sort((a, b) => (b.year ?? 0) - (a.year ?? 0));
  const removingItem = person.degrees.find((x) => x.id === removing);

  const open = (d: Degree | null) => {
    setForm(d ? degreeForm(d) : EMPTY_DEGREE);
    setTouched(false);
    action.setError(null);
    setEditing(d ? d.id : "new");
  };

  const submit = async () => {
    setTouched(true);
    if (!form.levelCode || !yearOk || !startYearOk || !degreeOrderOk) return;
    await action.run(
      () =>
        peopleApi.saveDegree(person.id, editing === "new" ? null : editing, {
          levelCode: form.levelCode,
          field: form.field.trim() || null,
          institutionName: form.institutionName.trim() || null,
          institutionRor: form.institutionRor.trim() || null,
          countryCode: form.countryCode || null,
          year: form.year ? Number(form.year) : null,
          thesisTitle: form.thesisTitle.trim() || null,
          facultyName: form.facultyName.trim() || null,
          departmentName: form.departmentName.trim() || null,
          startYear: form.startYear ? Number(form.startYear) : null,
          thesisStatus: form.thesisStatus || null,
          supervisorName: form.supervisorName.trim() || null,
        }),
      () => {
        toast.success(t("degreeSaved"));
        setEditing(null);
      },
    );
  };

  return (
    <PartCard
      title={t("tabs.degrees")}
      description={t("degreesDescription")}
      action={
        editing === null ? (
          <Button size="sm" onClick={() => open(null)}>
            <Plus aria-hidden="true" />
            {t("addDegree")}
          </Button>
        ) : null
      }
    >
      {sorted.length === 0 ? (
        <EmptyState icon={GraduationCap} title={t("noDegrees")} className="py-6" />
      ) : (
        <PartList>
          {sorted.map((d) => (
            <PartRow
              key={d.id}
              title={[levelLabel(d.levelCode), d.field].filter(Boolean).join(" · ")}
              meta={[
                d.institutionName || t("institutionUnknown"),
                d.facultyName,
                d.departmentName,
                d.countryCode ? countryLabel(d.countryCode) : null,
                d.startYear && d.year ? `${d.startYear}–${d.year}` : (d.year ?? d.startYear),
                d.thesisStatus ? thesisStatusLabel(d.thesisStatus) : null,
                d.supervisorName,
              ]
                .filter(Boolean)
                .join(" · ")}
              actions={
                <>
                  <Button variant="ghost" size="icon-sm" aria-label={t("editItem", { name: levelLabel(d.levelCode) })} onClick={() => open(d)}>
                    <Pencil aria-hidden="true" />
                  </Button>
                  <Button variant="ghost" size="icon-sm" aria-label={t("removeItem", { name: levelLabel(d.levelCode) })} onClick={() => setRemoving(d.id)}>
                    <Trash2 aria-hidden="true" />
                  </Button>
                </>
              }
            />
          ))}
        </PartList>
      )}
      {editing !== null ? (
        <AddForm
          title={editing === "new" ? t("addDegree") : t("editDegree")}
          onSubmit={submit}
          pending={action.pending}
          error={action.error}
          onCancel={() => setEditing(null)}
        >
          <div className="grid gap-5 sm:grid-cols-2">
            <FormField label={t("degreeLevel")} required error={touched && !form.levelCode ? vm("required") : undefined}>
              {(p) => (
                <RefSelect {...p} list="degree_level" value={form.levelCode || null} onChange={(v) => setForm({ ...form, levelCode: v ?? "" })} />
              )}
            </FormField>
            <FormField label={t("degreeField")}>
              {(p) => <Input {...p} value={form.field} maxLength={300} onChange={(e) => setForm({ ...form, field: e.target.value })} />}
            </FormField>
            <FormField label={t("degreeInstitution")} hint={t("degreeInstitutionHint")}>
              {(p) => (
                <Input {...p} value={form.institutionName} maxLength={300} onChange={(e) => setForm({ ...form, institutionName: e.target.value })} />
              )}
            </FormField>
            <FormField label={t("degreeRor")} hint={t("degreeRorHint")}>
              {(p) => (
                <Input
                  {...p}
                  value={form.institutionRor}
                  maxLength={64}
                  spellCheck={false}
                  className="font-mono"
                  onChange={(e) => setForm({ ...form, institutionRor: e.target.value })}
                />
              )}
            </FormField>
            <FormField label={t("country")}>
              {(p) => (
                <RefSelect {...p} list="country" value={form.countryCode || null} onChange={(v) => setForm({ ...form, countryCode: v ?? "" })} />
              )}
            </FormField>
            <FormField label={t("degreeFaculty")}>
              {(p) => <Input {...p} value={form.facultyName} maxLength={300} onChange={(e) => setForm({ ...form, facultyName: e.target.value })} />}
            </FormField>
            <FormField label={t("degreeDepartment")}>
              {(p) => (
                <Input {...p} value={form.departmentName} maxLength={300} onChange={(e) => setForm({ ...form, departmentName: e.target.value })} />
              )}
            </FormField>
            <FormField label={t("degreeStartYear")} error={touched && !startYearOk ? vm("invalid") : undefined}>
              {(p) => (
                <Input {...p} inputMode="numeric" maxLength={4} value={form.startYear} onChange={(e) => setForm({ ...form, startYear: e.target.value })} />
              )}
            </FormField>
            <FormField
              label={t("degreeYear")}
              error={touched && !yearOk ? vm("invalid") : touched && !degreeOrderOk ? vm("dateOrder") : undefined}
            >
              {(p) => (
                <Input {...p} inputMode="numeric" maxLength={4} value={form.year} onChange={(e) => setForm({ ...form, year: e.target.value })} />
              )}
            </FormField>
          </div>
          <FormField label={t("thesisTitle")}>
            {(p) => (
              <Input {...p} value={form.thesisTitle} maxLength={1000} onChange={(e) => setForm({ ...form, thesisTitle: e.target.value })} />
            )}
          </FormField>
          <div className="grid gap-5 sm:grid-cols-2">
            <FormField label={t("thesisStatus")}>
              {(p) => (
                <RefSelect {...p} list="thesis_status" clearable value={form.thesisStatus || null} onChange={(v) => setForm({ ...form, thesisStatus: v ?? "" })} />
              )}
            </FormField>
            <FormField label={t("supervisorName")}>
              {(p) => (
                <Input {...p} value={form.supervisorName} maxLength={300} onChange={(e) => setForm({ ...form, supervisorName: e.target.value })} />
              )}
            </FormField>
          </div>
        </AddForm>
      ) : null}
      <ConfirmDialog
        open={!!removingItem}
        onOpenChange={(o) => !o && setRemoving(null)}
        title={t("removeDegreeTitle")}
        description={removingItem ? t("removeDegreeDescription", { degree: levelLabel(removingItem.levelCode) }) : ""}
        confirmLabel={t("remove")}
        destructive
        onConfirm={async () => {
          if (!removingItem) return;
          await peopleApi.removeDegree(person.id, removingItem.id);
          toast.success(t("removed"));
          await action.refresh();
        }}
      />
    </PartCard>
  );
}

/* ---------------------------------------------------------------- administrative appointments */

export function AppointmentsTab({ person, canManage }: { person: PersonDetail; canManage: boolean }) {
  const t = useTranslations("people");
  const vm = useValidationMessage();
  const localDate = useLocalDate();
  const { path } = useUnitNames();
  const positionLabel = useRefLabel("admin_position");
  const action = useAction(person.id);
  const actingId = useId();
  const [adding, setAdding] = useState(false);
  const [ending, setEnding] = useState<string | null>(null);
  const [form, setForm] = useState({ positionCode: "", unitId: "", start: todayIso(), end: "", acting: false });
  const [touched, setTouched] = useState(false);
  const today = todayIso();
  const orderOk = !form.end || form.end >= form.start;
  const sorted = [...person.appointments].sort((a, b) => b.startDate.localeCompare(a.startDate));
  const endingItem = person.appointments.find((x) => x.id === ending);

  const submit = async () => {
    setTouched(true);
    if (!form.positionCode || !form.unitId || !form.start || !orderOk) return;
    await action.run(
      () =>
        peopleApi.addAppointment(person.id, {
          positionCode: form.positionCode,
          unitId: form.unitId,
          startDate: form.start,
          endDate: form.end || null,
          acting: form.acting,
        }),
      () => {
        toast.success(t("appointmentAdded"));
        setAdding(false);
        setTouched(false);
        setForm({ positionCode: "", unitId: "", start: todayIso(), end: "", acting: false });
      },
    );
  };

  return (
    <PartCard
      title={t("tabs.appointments")}
      description={t("appointmentsDescription")}
      action={
        canManage && !adding ? (
          <Button size="sm" onClick={() => setAdding(true)}>
            <Plus aria-hidden="true" />
            {t("addAppointment")}
          </Button>
        ) : null
      }
    >
      <Callout variant="accent" title={t("appointmentsGrantTitle")}>
        {t("appointmentsGrantBody")}
      </Callout>
      {!canManage ? <Callout variant="info">{t("appointmentsReadOnly")}</Callout> : null}
      {sorted.length === 0 ? (
        <EmptyState icon={Briefcase} title={t("noAppointments")} className="py-6" />
      ) : (
        <PartList>
          {sorted.map((a) => {
            const ended = !!a.endDate && a.endDate < today;
            return (
              <PartRow
                key={a.id}
                title={positionLabel(a.positionCode)}
                badges={
                  <>
                    {a.acting ? <Badge variant="warning">{t("acting")}</Badge> : null}
                    {ended ? <Badge variant="outline">{t("ended")}</Badge> : <Badge variant="success">{t("current")}</Badge>}
                  </>
                }
                meta={`${path(a.unitId)} · ${period(localDate, a.startDate, a.endDate, t("ongoing"))}`}
                actions={
                  canManage && !ended ? (
                    <Button variant="secondary" size="sm" onClick={() => setEnding(a.id)}>
                      <CalendarX2 aria-hidden="true" />
                      {t("end")}
                    </Button>
                  ) : null
                }
              />
            );
          })}
        </PartList>
      )}
      {adding ? (
        <AddForm title={t("addAppointment")} onSubmit={submit} pending={action.pending} error={action.error} onCancel={() => setAdding(false)}>
          <div className="grid gap-5 sm:grid-cols-2">
            <FormField label={t("adminPosition")} required error={touched && !form.positionCode ? vm("required") : undefined}>
              {(p) => (
                <RefSelect {...p} list="admin_position" value={form.positionCode || null} onChange={(v) => setForm({ ...form, positionCode: v ?? "" })} />
              )}
            </FormField>
            <FormField label={t("unit")} hint={t("appointmentUnitHint")} required error={touched && !form.unitId ? vm("required") : undefined}>
              {(p) => <UnitPicker {...p} value={form.unitId || null} onChange={(v) => setForm({ ...form, unitId: v ?? "" })} />}
            </FormField>
            <FormField label={t("startDate")} required error={touched && !form.start ? vm("required") : undefined}>
              {(p) => <Input {...p} type="date" value={form.start} onChange={(e) => setForm({ ...form, start: e.target.value })} />}
            </FormField>
            <FormField label={t("endDate")} error={touched && !orderOk ? vm("dateOrder") : undefined}>
              {(p) => <Input {...p} type="date" value={form.end} onChange={(e) => setForm({ ...form, end: e.target.value })} />}
            </FormField>
          </div>
          <div className="flex items-start gap-3">
            <Switch id={actingId} checked={form.acting} onCheckedChange={(v) => setForm({ ...form, acting: v })} />
            <div className="flex flex-col gap-0.5">
              <Label htmlFor={actingId}>{t("actingLabel")}</Label>
              <p className="text-xs text-muted">{t("actingHint")}</p>
            </div>
          </div>
        </AddForm>
      ) : null}
      <EndDialog
        open={!!endingItem}
        onOpenChange={(o) => !o && setEnding(null)}
        title={t("endAppointmentTitle")}
        description={endingItem ? t("endAppointmentDescription", { position: positionLabel(endingItem.positionCode) }) : ""}
        onConfirm={async (lastDay) => {
          if (!endingItem) return;
          await peopleApi.endAppointment(person.id, endingItem.id, lastDay);
          toast.success(t("appointmentEnded"));
          await action.refresh();
        }}
      />
    </PartCard>
  );
}

/* ---------------------------------------------------------------- identifiers */

const ID_HINTS: Record<string, string> = {
  orcid: "0000-0002-1825-0097",
  scopus: "57203751801",
  wos_researcher_id: "AAQ-2658-2020",
  google_scholar: "AbCdEfGhIjKl",
  openalex: "A5023888391",
};

const ID_URLS: Record<string, (v: string) => string> = {
  orcid: (v) => `https://orcid.org/${v}`,
  scopus: (v) => `https://www.scopus.com/authid/detail.uri?authorId=${v}`,
  wos_researcher_id: (v) => `https://www.webofscience.com/wos/author/record/${v}`,
  google_scholar: (v) => `https://scholar.google.com/citations?user=${v}`,
  openalex: (v) => `https://openalex.org/${v}`,
};

export function IdentifiersTab({ person }: { person: PersonDetail }) {
  const t = useTranslations("people");
  const vm = useValidationMessage();
  const schemeLabel = useRefLabel("identifier_scheme");
  const action = useAction(person.id);
  const [adding, setAdding] = useState(false);
  const [removing, setRemoving] = useState<string | null>(null);
  const [form, setForm] = useState({ scheme: "", value: "" });
  const [touched, setTouched] = useState(false);
  const removingItem = person.identifiers.find((x) => x.id === removing);

  const submit = async () => {
    setTouched(true);
    if (!form.scheme || !form.value.trim()) return;
    await action.run(
      () => peopleApi.addIdentifier(person.id, form.scheme, form.value.trim()),
      () => {
        toast.success(t("identifierAdded"));
        setAdding(false);
        setTouched(false);
        setForm({ scheme: "", value: "" });
      },
    );
  };

  return (
    <PartCard
      title={t("tabs.identifiers")}
      description={t("identifiersDescription")}
      action={
        !adding ? (
          <Button size="sm" onClick={() => setAdding(true)}>
            <Plus aria-hidden="true" />
            {t("addIdentifier")}
          </Button>
        ) : null
      }
    >
      {person.identifiers.length === 0 ? (
        <EmptyState icon={Fingerprint} title={t("noIdentifiers")} description={t("noIdentifiersBody")} className="py-6" />
      ) : (
        <PartList>
          {person.identifiers.map((x) => {
            const url = safeHttpUrl(ID_URLS[x.scheme]?.(encodeURIComponent(x.value.trim())));
            return (
              <PartRow
                key={x.id}
                title={schemeLabel(x.scheme)}
                badges={<Badge variant={x.verification === "SOURCE" || x.verification === "ORCID_OAUTH" ? "success" : "outline"}>{t(`verification.${x.verification}`)}</Badge>}
                meta={
                  url ? (
                    <a href={url} target="_blank" rel="noreferrer noopener" className="inline-flex items-center gap-1 font-mono text-accent hover:underline">
                      {x.value}
                      <ExternalLink className="size-3" aria-hidden="true" />
                    </a>
                  ) : (
                    <span className="font-mono">{x.value}</span>
                  )
                }
                actions={
                  <Button variant="ghost" size="icon-sm" aria-label={t("removeItem", { name: schemeLabel(x.scheme) })} onClick={() => setRemoving(x.id)}>
                    <Trash2 aria-hidden="true" />
                  </Button>
                }
              />
            );
          })}
        </PartList>
      )}
      {adding ? (
        <AddForm title={t("addIdentifier")} onSubmit={submit} pending={action.pending} error={action.error} onCancel={() => setAdding(false)}>
          <div className="grid gap-5 sm:grid-cols-2">
            <FormField label={t("identifierScheme")} required error={touched && !form.scheme ? vm("required") : undefined}>
              {(p) => (
                <RefSelect {...p} list="identifier_scheme" value={form.scheme || null} onChange={(v) => setForm({ ...form, scheme: v ?? "" })} />
              )}
            </FormField>
            <FormField
              label={t("identifierValue")}
              hint={ID_HINTS[form.scheme] ? t("identifierExample", { example: ID_HINTS[form.scheme] }) : undefined}
              required
              error={touched && !form.value.trim() ? vm("required") : undefined}
            >
              {(p) => (
                <Input
                  {...p}
                  value={form.value}
                  maxLength={200}
                  spellCheck={false}
                  className="font-mono"
                  onChange={(e) => setForm({ ...form, value: e.target.value })}
                />
              )}
            </FormField>
          </div>
        </AddForm>
      ) : null}
      <ConfirmDialog
        open={!!removingItem}
        onOpenChange={(o) => !o && setRemoving(null)}
        title={t("removeIdentifierTitle")}
        description={removingItem ? t("removeIdentifierDescription", { scheme: schemeLabel(removingItem.scheme), value: removingItem.value }) : ""}
        confirmLabel={t("remove")}
        destructive
        onConfirm={async () => {
          if (!removingItem) return;
          await peopleApi.removeIdentifier(person.id, removingItem.id);
          toast.success(t("removed"));
          await action.refresh();
        }}
      />
    </PartCard>
  );
}
