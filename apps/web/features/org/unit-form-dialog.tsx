"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { useLocale, useTranslations } from "next-intl";
import { useState } from "react";
import { Controller, useForm } from "react-hook-form";
import { z } from "@/lib/zod";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Dialog, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { LocalizedTextInput } from "@/components/ui/localized-text-input";
import { toast } from "@/components/ui/toast";
import { RefSelect } from "@/features/reference/ref-options";
import { isApiError } from "@/lib/api/errors";
import { orgApi } from "@/lib/api/endpoints";
import type { LocaleCode, OrgUnit, UnitInput } from "@/lib/api/types";
import { fromLocalizedValue, resolveText, toLocalizedValue } from "@/lib/localized";
import { applyServerFieldErrors, useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { optionalEmailField } from "@/lib/validation";
import { UNITS_KEY } from "./units";

export type UnitDialogState = { mode: "create"; parent: OrgUnit | null } | { mode: "edit"; unit: OrgUnit } | null;

const localized = z.object({ tr: z.string(), en: z.string(), az: z.string() });

function makeSchema(required: readonly LocaleCode[], creating: boolean) {
  return z
    .object({
      unitType: z.string(),
      name: localized,
      shortName: localized,
      code: z.string().trim().max(64, { error: "invalid" }),
      sortOrder: z.string().trim().regex(/^-?\d{0,6}$/, { error: "invalid" }),
      yoksisId: z.string().trim().max(32, { error: "invalid" }),
      website: z
        .string()
        .trim()
        .max(255, { error: "invalid" })
        .refine((v) => v === "" || /^https?:\/\/\S+$/.test(v), { error: "url" }),
      email: optionalEmailField(),
      validFrom: z.string(),
    })
    .superRefine((v, ctx) => {
      if (creating && !v.unitType) ctx.addIssue({ code: "custom", path: ["unitType"], message: "required" });
      if (required.some((l) => !v.name[l].trim())) {
        ctx.addIssue({ code: "custom", path: ["name"], message: "missingTranslations" });
      }
    });
}

/** "Go to it / merge" actions offered when the name is already taken under the same parent (409 duplicate_unit). */
export interface DuplicateActions {
  units: readonly OrgUnit[];
  onGoTo: (existingId: string) => void;
  onMergeInto: (unit: OrgUnit, existingId: string) => void;
}

export function UnitFormDialog({
  state,
  onClose,
  requiredLocales,
  duplicateActions,
}: {
  state: UnitDialogState;
  onClose: () => void;
  requiredLocales: readonly LocaleCode[];
  duplicateActions?: DuplicateActions;
}) {
  const t = useTranslations("org");
  const locale = useLocale();
  const title =
    state?.mode === "edit"
      ? t("editTitle")
      : state?.parent
        ? t("createChildTitle", { parent: resolveText(state.parent.name, locale) })
        : t("createTitle");
  return (
    <Dialog open={!!state} onOpenChange={(o) => !o && onClose()}>
      {state ? (
        <DialogContent size="lg" title={title}>
          <UnitForm
            key={state.mode === "edit" ? state.unit.id : `new-${state.parent?.id ?? "root"}`}
            state={state}
            requiredLocales={requiredLocales}
            onClose={onClose}
            duplicateActions={duplicateActions}
          />
        </DialogContent>
      ) : null}
    </Dialog>
  );
}

function UnitForm({
  state,
  requiredLocales,
  onClose,
  duplicateActions,
}: {
  state: NonNullable<UnitDialogState>;
  requiredLocales: readonly LocaleCode[];
  onClose: () => void;
  duplicateActions?: DuplicateActions;
}) {
  const t = useTranslations("org");
  const locale = useLocale();
  const [duplicate, setDuplicate] = useState<{ existingId: string | null } | null>(null);
  const tc = useTranslations("common");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const [error, setError] = useState<string | null>(null);
  const unit = state.mode === "edit" ? state.unit : null;
  const [schema] = useState(() => makeSchema(requiredLocales, !unit));
  const {
    register,
    control,
    handleSubmit,
    setError: setFieldError,
    formState: { errors },
  } = useForm<z.input<typeof schema>, unknown, z.output<typeof schema>>({
    resolver: zodResolver(schema),
    defaultValues: {
      unitType: unit?.unitType ?? "",
      name: toLocalizedValue(unit?.name),
      shortName: toLocalizedValue(unit?.shortName),
      code: unit?.code ?? "",
      sortOrder: String(unit?.sortOrder ?? 0),
      yoksisId: unit?.yoksisId ?? "",
      website: unit?.website ?? "",
      email: unit?.email ?? "",
      validFrom: unit?.validFrom ?? "",
    },
  });

  const mutation = useMutation({
    mutationFn: (v: z.output<typeof schema>) => {
      const short = fromLocalizedValue(v.shortName);
      const body: UnitInput = {
        name: fromLocalizedValue(v.name),
        shortName: short.tr || short.en || short.az ? short : null,
        code: v.code || null,
        sortOrder: Number(v.sortOrder || 0),
        yoksisId: v.yoksisId || null,
        website: v.website || null,
        email: v.email || null,
        validFrom: v.validFrom || null,
      };
      return unit
        ? orgApi.update(unit.id, unit.version, body)
        : orgApi.create({ unitType: v.unitType, parentId: state.mode === "create" ? (state.parent?.id ?? null) : null, unit: body });
    },
    onSuccess: () => {
      toast.success(unit ? t("updated") : t("created"));
      void queryClient.invalidateQueries({ queryKey: UNITS_KEY });
      onClose();
    },
  });

  const onSubmit = handleSubmit(async (v) => {
    setError(null);
    setDuplicate(null);
    try {
      await mutation.mutateAsync(v);
    } catch (e) {
      if (isApiError(e) && e.code === "duplicate_unit") {
        setDuplicate({ existingId: typeof e.body.existingId === "string" ? e.body.existingId : null });
        return;
      }
      setError(problem(e));
      if (isApiError(e) && e.code === "stale_version") void queryClient.invalidateQueries({ queryKey: UNITS_KEY });
      applyServerFieldErrors(e, setFieldError, {
        unitType: "unitType",
        "unit.name": "name",
        "unit.code": "code",
        "unit.website": "website",
        "unit.email": "email",
        "unit.yoksisId": "yoksisId",
      });
    }
  });

  const existing = duplicate?.existingId ? duplicateActions?.units.find((u) => u.id === duplicate.existingId) : undefined;
  const existingName = existing ? resolveText(existing.name, locale) : t("duplicateExisting");

  return (
    <form onSubmit={onSubmit} noValidate className="flex flex-col gap-5">
      {error ? <Callout variant="danger">{error}</Callout> : null}
      {duplicate ? (
        <Callout variant="warning" title={t("duplicateTitle")}>
          <p>{unit ? t("duplicateBody", { name: existingName }) : t("duplicateBodyCreate", { name: existingName })}</p>
          {duplicate.existingId && duplicateActions ? (
            <div className="mt-2 flex flex-wrap gap-2">
              <Button size="sm" variant="secondary" onClick={() => duplicateActions.onGoTo(duplicate.existingId!)}>
                {t("goToUnit")}
              </Button>
              {unit ? (
                <Button size="sm" variant="secondary" onClick={() => duplicateActions.onMergeInto(unit, duplicate.existingId!)}>
                  {t("mergeIntoExisting")}
                </Button>
              ) : null}
            </div>
          ) : null}
        </Callout>
      ) : null}
      {!unit ? (
        <FormField label={t("typeLabel")} hint={state.mode === "create" && !state.parent ? t("rootTypeHint") : undefined} error={vm(errors.unitType?.message)} required>
          {(p) => (
            <Controller
              control={control}
              name="unitType"
              render={({ field }) => (
                <RefSelect {...p} list="unit_type" value={field.value || null} onChange={(v) => field.onChange(v ?? "")} />
              )}
            />
          )}
        </FormField>
      ) : null}
      <Controller
        control={control}
        name="name"
        render={({ field }) => (
          <LocalizedTextInput
            label={t("name")}
            value={field.value}
            onChange={field.onChange}
            required={requiredLocales}
            error={vm(errors.name?.message ?? errors.name?.root?.message)}
            maxLength={300}
          />
        )}
      />
      <Controller
        control={control}
        name="shortName"
        render={({ field }) => (
          <LocalizedTextInput label={t("shortName")} value={field.value} onChange={field.onChange} required={[]} maxLength={60} />
        )}
      />
      <div className="grid gap-5 sm:grid-cols-2">
        <FormField label={t("code")} hint={t("codeHint")} error={vm(errors.code?.message)}>
          {(p) => <Input {...p} {...register("code")} spellCheck={false} className="font-mono" maxLength={64} />}
        </FormField>
        <FormField label={t("sortOrder")} error={vm(errors.sortOrder?.message)}>
          {(p) => <Input {...p} {...register("sortOrder")} inputMode="numeric" />}
        </FormField>
        <FormField label={t("yoksisId")} error={vm(errors.yoksisId?.message)}>
          {(p) => <Input {...p} {...register("yoksisId")} spellCheck={false} className="font-mono" maxLength={32} />}
        </FormField>
        <FormField label={t("validFrom")}>{(p) => <Input {...p} {...register("validFrom")} type="date" />}</FormField>
        <FormField label={t("website")} error={vm(errors.website?.message)}>
          {(p) => <Input {...p} {...register("website")} type="url" placeholder="https://" />}
        </FormField>
        <FormField label={t("email")} error={vm(errors.email?.message)}>
          {(p) => <Input {...p} {...register("email")} type="email" />}
        </FormField>
      </div>
      <DialogFooter>
        <Button variant="secondary" onClick={onClose}>
          {tc("cancel")}
        </Button>
        <Button type="submit" loading={mutation.isPending}>
          {unit ? tc("save") : tc("create")}
        </Button>
      </DialogFooter>
    </form>
  );
}
