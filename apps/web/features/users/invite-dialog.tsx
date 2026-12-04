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
import { Select } from "@/components/ui/select";
import { toast } from "@/components/ui/toast";
import { isAppLocale } from "@/i18n/routing";
import { usersApi } from "@/lib/api/endpoints";
import { LOCALE_CODES, type LocaleCode } from "@/lib/api/types";
import { applyServerFieldErrors, useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { displayNameField, emailField, localeEnum } from "@/lib/validation";

const schema = z.object({ email: emailField(), displayName: displayNameField(), locale: localeEnum });
type Values = z.input<typeof schema>;

export function InviteDialog({ open, onOpenChange }: { open: boolean; onOpenChange: (open: boolean) => void }) {
  const t = useTranslations("users");
  const tl = useTranslations("locale");
  const tc = useTranslations("common");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const uiLocale = useLocale();
  const queryClient = useQueryClient();
  const [error, setError] = useState<string | null>(null);
  const defaults: Values = { email: "", displayName: "", locale: isAppLocale(uiLocale) ? uiLocale : "tr" };
  const {
    register,
    control,
    handleSubmit,
    reset,
    setError: setFieldError,
    formState: { errors },
  } = useForm<Values, unknown, z.output<typeof schema>>({ resolver: zodResolver(schema), defaultValues: defaults });

  const mutation = useMutation({
    mutationFn: usersApi.invite,
    onSuccess: (user) => {
      toast.success(t("invited", { email: user.email }));
      void queryClient.invalidateQueries({ queryKey: ["admin", "users"] });
      reset(defaults);
      onOpenChange(false);
    },
  });

  const onSubmit = handleSubmit(async (values) => {
    setError(null);
    try {
      await mutation.mutateAsync(values);
    } catch (e) {
      setError(problem(e));
      applyServerFieldErrors(e, setFieldError, { email: "email", displayName: "displayName" });
    }
  });

  return (
    <Dialog
      open={open}
      onOpenChange={(o) => {
        if (!o) {
          reset(defaults);
          setError(null);
        }
        onOpenChange(o);
      }}
    >
      <DialogContent title={t("inviteTitle")} description={t("inviteDescription")}>
        <form onSubmit={onSubmit} noValidate className="flex flex-col gap-5">
          {error ? <Callout variant="danger">{error}</Callout> : null}
          <FormField label={t("displayName")} error={vm(errors.displayName?.message)} required>
            {(p) => <Input {...p} {...register("displayName")} autoComplete="off" />}
          </FormField>
          <FormField label={t("email")} error={vm(errors.email?.message)} required>
            {(p) => <Input {...p} {...register("email")} type="email" autoComplete="off" />}
          </FormField>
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
          <DialogFooter>
            <Button variant="secondary" onClick={() => onOpenChange(false)}>
              {tc("cancel")}
            </Button>
            <Button type="submit" loading={mutation.isPending}>
              {t("inviteSubmit")}
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
