"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Controller, useForm } from "react-hook-form";
import { z } from "@/lib/zod";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Dialog, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { toast } from "@/components/ui/toast";
import { UnitPicker } from "@/features/org/unit-picker";
import { RefSelect } from "@/features/reference/ref-options";
import { useRouter } from "@/i18n/navigation";
import { peopleApi } from "@/lib/api/endpoints";
import { applyServerFieldErrors, useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { todayIso } from "@/lib/utils";
import { LIMITS, optionalEmailField, requiredText } from "@/lib/validation";

const schema = z.object({
  givenName: requiredText().max(LIMITS.nameMax, { error: "nameTooLong" }),
  familyName: requiredText().max(LIMITS.nameMax, { error: "nameTooLong" }),
  patronymic: z.string().trim().max(LIMITS.nameMax, { error: "nameTooLong" }),
  email: optionalEmailField(),
  unitId: requiredText(),
  staffPosition: requiredText(),
  startDate: requiredText(),
});
type Values = z.input<typeof schema>;

export function CreatePersonDialog({ open, onOpenChange }: { open: boolean; onOpenChange: (open: boolean) => void }) {
  const t = useTranslations("people");
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      {open ? (
        <DialogContent size="lg" title={t("createTitle")} description={`${t("createDescription")} ${t("publicProfileDefaultNote")}`}>
          <CreatePersonForm onClose={() => onOpenChange(false)} />
        </DialogContent>
      ) : null}
    </Dialog>
  );
}

function CreatePersonForm({ onClose }: { onClose: () => void }) {
  const t = useTranslations("people");
  const tc = useTranslations("common");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const router = useRouter();
  const queryClient = useQueryClient();
  const [error, setError] = useState<string | null>(null);
  const {
    register,
    control,
    handleSubmit,
    setError: setFieldError,
    formState: { errors },
  } = useForm<Values, unknown, z.output<typeof schema>>({
    resolver: zodResolver(schema),
    defaultValues: {
      givenName: "",
      familyName: "",
      patronymic: "",
      email: "",
      unitId: "",
      staffPosition: "",
      startDate: todayIso(),
    },
  });

  const mutation = useMutation({
    mutationFn: (v: z.output<typeof schema>) =>
      peopleApi.create({
        person: {
          givenName: v.givenName,
          familyName: v.familyName,
          patronymic: v.patronymic || null,
          manualVariants: null,
          email: v.email || null,
          gender: null,
          birthYear: null,
          biography: null,
          researchInterests: null,
          // M7: the institution's publicProfileDefault decides (opt-in unless the institution says otherwise).
          publicProfile: null,
          phone: null,
          office: null,
          website: null,
          contactPublic: false,
        },
        unitId: v.unitId,
        staffPosition: v.staffPosition,
        startDate: v.startDate,
      }),
    onSuccess: (created) => {
      toast.success(t("created"));
      void queryClient.invalidateQueries({ queryKey: ["admin", "people"] });
      onClose();
      router.push(`/panel/admin/people/${created.id}`);
    },
  });

  const onSubmit = handleSubmit(async (v) => {
    setError(null);
    try {
      await mutation.mutateAsync(v);
    } catch (e) {
      setError(problem(e));
      applyServerFieldErrors(e, setFieldError, {
        "person.givenName": "givenName",
        "person.familyName": "familyName",
        "person.email": "email",
        unitId: "unitId",
        staffPosition: "staffPosition",
        startDate: "startDate",
      });
    }
  });

  return (
    <form onSubmit={onSubmit} noValidate className="flex flex-col gap-5">
      {error ? <Callout variant="danger">{error}</Callout> : null}
      <div className="grid gap-5 sm:grid-cols-2">
        <FormField label={t("givenName")} error={vm(errors.givenName?.message)} required>
          {(p) => <Input {...p} {...register("givenName")} autoComplete="off" />}
        </FormField>
        <FormField label={t("familyName")} error={vm(errors.familyName?.message)} required>
          {(p) => <Input {...p} {...register("familyName")} autoComplete="off" />}
        </FormField>
        <FormField label={t("patronymic")} hint={t("patronymicHint")} error={vm(errors.patronymic?.message)}>
          {(p) => <Input {...p} {...register("patronymic")} autoComplete="off" />}
        </FormField>
        <FormField label={t("email")} hint={t("emailHint")} error={vm(errors.email?.message)}>
          {(p) => <Input {...p} {...register("email")} type="email" autoComplete="off" />}
        </FormField>
      </div>
      <fieldset className="flex flex-col gap-5 rounded-md border border-border bg-surface-2/50 p-4">
        <legend className="px-1 text-sm font-semibold">{t("firstAffiliation")}</legend>
        <FormField label={t("unit")} error={vm(errors.unitId?.message)} required>
          {(p) => (
            <Controller
              control={control}
              name="unitId"
              render={({ field }) => <UnitPicker {...p} value={field.value || null} onChange={(v) => field.onChange(v ?? "")} />}
            />
          )}
        </FormField>
        <div className="grid gap-5 sm:grid-cols-2">
          <FormField label={t("staffPosition")} error={vm(errors.staffPosition?.message)} required>
            {(p) => (
              <Controller
                control={control}
                name="staffPosition"
                render={({ field }) => (
                  <RefSelect {...p} list="staff_position" value={field.value || null} onChange={(v) => field.onChange(v ?? "")} />
                )}
              />
            )}
          </FormField>
          <FormField label={t("startDate")} error={vm(errors.startDate?.message)} required>
            {(p) => <Input {...p} {...register("startDate")} type="date" />}
          </FormField>
        </div>
      </fieldset>
      <DialogFooter>
        <Button variant="secondary" onClick={onClose}>
          {tc("cancel")}
        </Button>
        <Button type="submit" loading={mutation.isPending}>
          {tc("create")}
        </Button>
      </DialogFooter>
    </form>
  );
}
