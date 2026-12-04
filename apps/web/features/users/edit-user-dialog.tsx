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
import { Select } from "@/components/ui/select";
import { toast } from "@/components/ui/toast";
import { isApiError } from "@/lib/api/errors";
import { usersApi } from "@/lib/api/endpoints";
import { LOCALE_CODES, type AdminUser, type LocaleCode, type UserStatus } from "@/lib/api/types";
import { applyServerFieldErrors, useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { displayNameField, localeEnum } from "@/lib/validation";

const schema = z.object({
  displayName: displayNameField(),
  locale: localeEnum,
  status: z.enum(["INVITED", "ACTIVE", "DISABLED"]),
});
type Values = z.input<typeof schema>;

function toValues(user: AdminUser): Values {
  const locale = LOCALE_CODES.find((l) => l === user.locale) ?? "tr";
  return { displayName: user.displayName, locale, status: user.status };
}

/**
 * Edits with optimistic locking: the row's `version` is sent back and a concurrent change
 * answers 409 stale_version. The list is then refetched so the dialog shows the latest data.
 */
export function EditUserDialog({ user, onClose }: { user: AdminUser | null; onClose: () => void }) {
  return (
    <Dialog open={!!user} onOpenChange={(o) => !o && onClose()}>
      {/* Keyed by id only: after a stale_version refetch the typed edits survive and the new version is used. */}
      {user ? <EditUserForm key={user.id} user={user} onClose={onClose} /> : null}
    </Dialog>
  );
}

function EditUserForm({ user, onClose }: { user: AdminUser; onClose: () => void }) {
  const t = useTranslations("users");
  const ts = useTranslations("users.status");
  const tl = useTranslations("locale");
  const tc = useTranslations("common");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const [error, setError] = useState<string | null>(null);
  const {
    register,
    control,
    handleSubmit,
    setError: setFieldError,
    formState: { errors, isDirty },
  } = useForm<Values, unknown, z.output<typeof schema>>({ resolver: zodResolver(schema), defaultValues: toValues(user) });

  const mutation = useMutation({
    mutationFn: (v: z.output<typeof schema>) => usersApi.update(user.id, { ...v, version: user.version }),
    onSuccess: () => {
      toast.success(t("updated"));
      void queryClient.invalidateQueries({ queryKey: ["admin", "users"] });
      onClose();
    },
  });

  const onSubmit = handleSubmit(async (values) => {
    setError(null);
    try {
      await mutation.mutateAsync(values);
    } catch (e) {
      setError(problem(e));
      if (isApiError(e) && e.code === "stale_version") {
        void queryClient.invalidateQueries({ queryKey: ["admin", "users"] });
      }
      applyServerFieldErrors(e, setFieldError, { displayName: "displayName", locale: "locale", status: "status" });
    }
  });

  const invited = user.status === "INVITED";
  const statusOptions: { value: UserStatus; label: string; disabled?: boolean }[] = [
    { value: "ACTIVE", label: ts("ACTIVE"), disabled: invited },
    { value: "DISABLED", label: ts("DISABLED") },
    ...(invited ? [{ value: "INVITED" as const, label: ts("INVITED") }] : []),
  ];

  return (
    <DialogContent title={t("editTitle")} description={t("editDescription", { email: user.email })}>
      <form onSubmit={onSubmit} noValidate className="flex flex-col gap-5">
        {error ? <Callout variant="danger">{error}</Callout> : null}
        <FormField label={t("displayName")} error={vm(errors.displayName?.message)} required>
          {(p) => <Input {...p} {...register("displayName")} autoComplete="off" />}
        </FormField>
        <div className="grid gap-5 sm:grid-cols-2">
          <FormField label={t("locale")} required>
            {(p) => (
              <Controller
                control={control}
                name="locale"
                render={({ field }) => (
                  <Select<LocaleCode>
                    {...p}
                    value={field.value}
                    onValueChange={field.onChange}
                    options={LOCALE_CODES.map((l) => ({ value: l, label: <span lang={l}>{tl(l)}</span> }))}
                  />
                )}
              />
            )}
          </FormField>
          <FormField label={t("statusLabel")} hint={invited ? t("invitedStatusNote") : undefined} required>
            {(p) => (
              <Controller
                control={control}
                name="status"
                render={({ field }) => (
                  <Select<UserStatus> {...p} value={field.value} onValueChange={field.onChange} options={statusOptions} />
                )}
              />
            )}
          </FormField>
        </div>
        <DialogFooter>
          <Button variant="secondary" onClick={onClose}>
            {tc("cancel")}
          </Button>
          <Button type="submit" loading={mutation.isPending} disabled={!isDirty}>
            {tc("save")}
          </Button>
        </DialogFooter>
      </form>
    </DialogContent>
  );
}
