"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { useForm } from "react-hook-form";
import { z } from "@/lib/zod";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { toast } from "@/components/ui/toast";
import { isApiError } from "@/lib/api/errors";
import { authApi } from "@/lib/api/endpoints";
import { useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { LIMITS, passwordContainsEmail, passwordField, requiredText } from "@/lib/validation";

function makeSchema(email: string) {
  return z
    .object({ currentPassword: requiredText(), newPassword: passwordField(), confirm: z.string() })
    .superRefine((v, ctx) => {
      if (v.newPassword !== v.confirm) {
        ctx.addIssue({ code: "custom", path: ["confirm"], message: "passwordsMismatch" });
      }
      if (passwordContainsEmail(v.newPassword, email)) {
        ctx.addIssue({ code: "custom", path: ["newPassword"], message: "passwordContainsEmail" });
      }
    });
}

export function ChangePasswordForm({ email }: { email: string }) {
  const t = useTranslations("account");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const [error, setError] = useState<string | null>(null);
  const [schema] = useState(() => makeSchema(email));
  const {
    register,
    handleSubmit,
    reset,
    setError: setFieldError,
    formState: { errors, isSubmitting },
  } = useForm<z.input<typeof schema>, unknown, z.output<typeof schema>>({
    resolver: zodResolver(schema),
    defaultValues: { currentPassword: "", newPassword: "", confirm: "" },
  });

  const onSubmit = handleSubmit(async (v) => {
    setError(null);
    try {
      await authApi.changePassword({ currentPassword: v.currentPassword, newPassword: v.newPassword });
      reset();
      toast.success(t("passwordChanged"));
    } catch (e) {
      setError(problem(e));
      if (isApiError(e) && e.code === "password_incorrect") setFieldError("currentPassword", { type: "server" });
      else if (isApiError(e) && e.code.startsWith("password_")) setFieldError("newPassword", { type: "server" });
    }
  });

  return (
    <Card>
      <form onSubmit={onSubmit} noValidate>
        <CardHeader>
          <CardTitle>{t("passwordTitle")}</CardTitle>
          <CardDescription>{t("passwordDescription")}</CardDescription>
        </CardHeader>
        <CardContent className="flex flex-col gap-5">
          {error ? <Callout variant="danger">{error}</Callout> : null}
          {/* Lets password managers associate the change with the right account. */}
          <input type="email" name="username" autoComplete="username" value={email} readOnly hidden />
          <FormField label={t("currentPassword")} error={vm(errors.currentPassword?.message)} required>
            {(p) => <Input {...p} {...register("currentPassword")} type="password" autoComplete="current-password" />}
          </FormField>
          <div className="grid gap-5 sm:grid-cols-2">
            <FormField
              label={t("newPassword")}
              hint={t("passwordHint", { passwordMin: LIMITS.passwordMin })}
              error={vm(errors.newPassword?.message)}
              required
            >
              {(p) => <Input {...p} {...register("newPassword")} type="password" autoComplete="new-password" />}
            </FormField>
            <FormField label={t("confirmPassword")} error={vm(errors.confirm?.message)} required>
              {(p) => <Input {...p} {...register("confirm")} type="password" autoComplete="new-password" />}
            </FormField>
          </div>
        </CardContent>
        <CardFooter>
          <Button type="submit" loading={isSubmitting}>
            {t("changePassword")}
          </Button>
        </CardFooter>
      </form>
    </Card>
  );
}
