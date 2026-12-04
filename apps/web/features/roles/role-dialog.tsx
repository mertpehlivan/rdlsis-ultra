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
import { LocalizedTextInput } from "@/components/ui/localized-text-input";
import { toast } from "@/components/ui/toast";
import { accessApi } from "@/lib/api/endpoints";
import type { LocaleCode, Role } from "@/lib/api/types";
import { fromLocalizedValue, toLocalizedValue } from "@/lib/localized";
import { applyServerFieldErrors, useProblemMessage, useValidationMessage } from "@/lib/use-messages";

const localized = z.object({ tr: z.string(), en: z.string(), az: z.string() });

function makeSchema(required: readonly LocaleCode[]) {
  return z
    .object({
      code: z.string().trim().regex(/^[A-Z][A-Z0-9_]{1,63}$/, { error: "roleCode" }),
      name: localized,
      description: localized,
    })
    .superRefine((v, ctx) => {
      if (required.some((l) => !v.name[l].trim())) {
        ctx.addIssue({ code: "custom", path: ["name"], message: "missingTranslations" });
      }
    });
}

export type RoleDialogState = { mode: "create" } | { mode: "edit"; role: Role } | null;

export function RoleDialog({
  state,
  onClose,
  requiredLocales,
}: {
  state: RoleDialogState;
  onClose: () => void;
  requiredLocales: readonly LocaleCode[];
}) {
  const t = useTranslations("roles");
  return (
    <Dialog open={!!state} onOpenChange={(o) => !o && onClose()}>
      {state ? (
        <DialogContent
          size="lg"
          title={state.mode === "create" ? t("createRole") : t("editRole")}
          description={state.mode === "edit" ? state.role.code : undefined}
        >
          <RoleForm
            key={state.mode === "edit" ? state.role.code : "new"}
            role={state.mode === "edit" ? state.role : null}
            requiredLocales={requiredLocales}
            onClose={onClose}
          />
        </DialogContent>
      ) : null}
    </Dialog>
  );
}

function RoleForm({
  role,
  requiredLocales,
  onClose,
}: {
  role: Role | null;
  requiredLocales: readonly LocaleCode[];
  onClose: () => void;
}) {
  const t = useTranslations("roles");
  const tc = useTranslations("common");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const [error, setError] = useState<string | null>(null);
  const [schema] = useState(() => makeSchema(requiredLocales));
  const {
    register,
    control,
    handleSubmit,
    setError: setFieldError,
    formState: { errors },
  } = useForm<z.input<typeof schema>, unknown, z.output<typeof schema>>({
    resolver: zodResolver(schema),
    defaultValues: {
      code: role?.code ?? "",
      name: toLocalizedValue(role?.name),
      description: toLocalizedValue(role?.description),
    },
  });

  const mutation = useMutation({
    mutationFn: (v: z.output<typeof schema>) => {
      const description = fromLocalizedValue(v.description);
      const fields = {
        name: fromLocalizedValue(v.name),
        description: description.tr || description.en || description.az ? description : null,
        permissions: role?.permissions ?? [],
      };
      return role
        ? accessApi.updateRole(role.code, { ...fields, version: role.version })
        : accessApi.createRole({ ...fields, code: v.code });
    },
    onSuccess: () => {
      toast.success(role ? t("updated") : t("created"));
      void queryClient.invalidateQueries({ queryKey: ["admin", "roles"] });
      onClose();
    },
  });

  const onSubmit = handleSubmit(async (v) => {
    setError(null);
    try {
      await mutation.mutateAsync(v);
    } catch (e) {
      setError(problem(e));
      applyServerFieldErrors(e, setFieldError, { code: "code", name: "name" });
    }
  });

  return (
    <form onSubmit={onSubmit} noValidate className="flex flex-col gap-5">
      {error ? <Callout variant="danger">{error}</Callout> : null}
      <FormField label={t("code")} hint={t("codeHint")} error={vm(errors.code?.message)} required>
        {(p) => (
          <Input
            {...p}
            {...register("code", { setValueAs: (v: string) => v.toUpperCase() })}
            readOnly={!!role}
            spellCheck={false}
            className="font-mono uppercase read-only:bg-surface-2"
            maxLength={64}
          />
        )}
      </FormField>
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
            maxLength={200}
          />
        )}
      />
      <Controller
        control={control}
        name="description"
        render={({ field }) => (
          <LocalizedTextInput label={t("descriptionField")} value={field.value} onChange={field.onChange} required={[]} multiline />
        )}
      />
      <DialogFooter>
        <Button variant="secondary" onClick={onClose}>
          {tc("cancel")}
        </Button>
        <Button type="submit" loading={mutation.isPending}>
          {tc("save")}
        </Button>
      </DialogFooter>
    </form>
  );
}
