"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import { CheckCircle2, KeyRound, UserRoundCheck } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { useForm } from "react-hook-form";
import { z } from "@/lib/zod";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { Link } from "@/i18n/navigation";
import { isApiError } from "@/lib/api/errors";
import { authApi } from "@/lib/api/endpoints";
import { useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { LIMITS, passwordField } from "@/lib/validation";
import { AuthCard } from "./auth-card";

const schema = z
  .object({ password: passwordField(), confirm: z.string() })
  .refine((v) => v.password === v.confirm, { path: ["confirm"], message: "passwordsMismatch" });

/** Shared by /auth/reset/[token] and /auth/invitation/[token]. */
export function SetPasswordForm({ token, mode }: { token: string; mode: "reset" | "invitation" }) {
  const t = useTranslations("auth");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const [done, setDone] = useState(false);
  const [error, setError] = useState<{ message: string; tokenInvalid: boolean } | null>(null);
  const {
    register,
    handleSubmit,
    setError: setFieldError,
    formState: { errors, isSubmitting },
  } = useForm<z.input<typeof schema>, unknown, z.output<typeof schema>>({
    resolver: zodResolver(schema),
    defaultValues: { password: "", confirm: "" },
  });

  const copy =
    mode === "reset"
      ? { icon: KeyRound, title: t("resetTitle"), description: t("resetDescription"), submit: t("resetSubmit") }
      : {
          icon: UserRoundCheck,
          title: t("invitationTitle"),
          description: t("invitationDescription"),
          submit: t("invitationSubmit"),
        };

  const login = (
    <Link href="/auth/login" className="text-accent underline-offset-4 hover:underline">
      {t("backToLogin")}
    </Link>
  );

  if (done) {
    return (
      <AuthCard
        icon={CheckCircle2}
        title={mode === "reset" ? t("resetDoneTitle") : t("invitationDoneTitle")}
        description={mode === "reset" ? t("resetDoneBody") : t("invitationDoneBody")}
      >
        <Button asChild size="lg" className="w-full">
          <Link href="/auth/login">{t("submit")}</Link>
        </Button>
      </AuthCard>
    );
  }

  const onSubmit = handleSubmit(async ({ password }) => {
    setError(null);
    try {
      const body = { token, password };
      if (mode === "reset") await authApi.resetPassword(body);
      else await authApi.acceptInvitation(body);
      setDone(true);
    } catch (e) {
      const tokenInvalid = isApiError(e) && e.code === "token_invalid";
      setError({ message: problem(e), tokenInvalid });
      if (isApiError(e) && e.code.startsWith("password_")) {
        setFieldError("password", { type: "server" });
      }
    }
  });

  return (
    <AuthCard icon={copy.icon} title={copy.title} description={copy.description} footer={login}>
      <form onSubmit={onSubmit} noValidate className="flex flex-col gap-5">
        {error ? (
          <Callout
            variant="danger"
            action={
              error.tokenInvalid && mode === "reset" ? (
                <Button asChild variant="secondary" size="sm">
                  <Link href="/auth/forgot">{t("requestNewLink")}</Link>
                </Button>
              ) : null
            }
          >
            {error.message}
          </Callout>
        ) : null}
        <FormField
          label={t("newPassword")}
          hint={t("passwordHint", { passwordMin: LIMITS.passwordMin })}
          error={vm(errors.password?.message)}
          required
        >
          {(p) => <Input {...p} {...register("password")} type="password" autoComplete="new-password" autoFocus />}
        </FormField>
        <FormField label={t("confirmPassword")} error={vm(errors.confirm?.message)} required>
          {(p) => <Input {...p} {...register("confirm")} type="password" autoComplete="new-password" />}
        </FormField>
        <Button type="submit" size="lg" loading={isSubmitting} className="w-full">
          {copy.submit}
        </Button>
      </form>
    </AuthCard>
  );
}
