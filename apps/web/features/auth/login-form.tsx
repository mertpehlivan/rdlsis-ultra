"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import { LockKeyhole, ShieldCheck } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState, useTransition } from "react";
import { useForm } from "react-hook-form";
import { z } from "@/lib/zod";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { Link, useRouter } from "@/i18n/navigation";
import { authApi } from "@/lib/api/endpoints";
import { useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { emailField, otpField, requiredText } from "@/lib/validation";
import { AuthCard } from "./auth-card";

const credentialsSchema = z.object({ email: emailField(), password: requiredText() });
const codeSchema = z.object({ code: otpField() });

export function LoginForm({ returnTo, sessionExpired = false }: { returnTo: string; sessionExpired?: boolean }) {
  const t = useTranslations("auth");
  const router = useRouter();
  const [stage, setStage] = useState<"credentials" | "mfa">("credentials");
  const [, startTransition] = useTransition();

  const finish = () =>
    startTransition(() => {
      router.replace(returnTo);
      router.refresh();
    });

  if (stage === "mfa") {
    return (
      <AuthCard icon={ShieldCheck} title={t("mfaTitle")} description={t("mfaDescription")}>
        <MfaStep onDone={finish} onRestart={() => setStage("credentials")} />
      </AuthCard>
    );
  }
  return (
    <AuthCard
      icon={LockKeyhole}
      title={t("loginTitle")}
      description={t("loginDescription")}
      footer={
        <Link href="/auth/forgot" className="text-accent underline-offset-4 hover:underline">
          {t("forgotLink")}
        </Link>
      }
    >
      {sessionExpired ? (
        <Callout variant="warning" className="mb-4">
          {t("sessionExpired")}
        </Callout>
      ) : null}
      <CredentialsStep onAuthenticated={finish} onMfaRequired={() => setStage("mfa")} />
    </AuthCard>
  );
}

function CredentialsStep({ onAuthenticated, onMfaRequired }: { onAuthenticated: () => void; onMfaRequired: () => void }) {
  const t = useTranslations("auth");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const [error, setError] = useState<string | null>(null);
  const {
    register,
    handleSubmit,
    formState: { errors, isSubmitting },
  } = useForm<z.input<typeof credentialsSchema>, unknown, z.output<typeof credentialsSchema>>({
    resolver: zodResolver(credentialsSchema),
    defaultValues: { email: "", password: "" },
  });

  const onSubmit = handleSubmit(async (values) => {
    setError(null);
    try {
      const result = await authApi.login(values);
      if (result.status === "MFA_REQUIRED") onMfaRequired();
      else onAuthenticated();
    } catch (e) {
      setError(problem(e));
    }
  });

  return (
    <form onSubmit={onSubmit} noValidate className="flex flex-col gap-5">
      {error ? <Callout variant="danger">{error}</Callout> : null}
      <FormField label={t("email")} error={vm(errors.email?.message)} required>
        {(p) => <Input {...p} {...register("email")} type="email" autoComplete="username" autoFocus />}
      </FormField>
      <FormField label={t("password")} error={vm(errors.password?.message)} required>
        {(p) => <Input {...p} {...register("password")} type="password" autoComplete="current-password" />}
      </FormField>
      <Button type="submit" size="lg" loading={isSubmitting} className="mt-1 w-full">
        {isSubmitting ? t("submitting") : t("submit")}
      </Button>
    </form>
  );
}

function MfaStep({ onDone, onRestart }: { onDone: () => void; onRestart: () => void }) {
  const t = useTranslations("auth");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const [error, setError] = useState<string | null>(null);
  const {
    register,
    handleSubmit,
    setFocus,
    resetField,
    formState: { errors, isSubmitting },
  } = useForm<z.input<typeof codeSchema>, unknown, z.output<typeof codeSchema>>({
    resolver: zodResolver(codeSchema),
    defaultValues: { code: "" },
  });

  const onSubmit = handleSubmit(async ({ code }) => {
    setError(null);
    try {
      await authApi.verifyMfa(code);
      onDone();
    } catch (e) {
      setError(problem(e));
      resetField("code");
      setFocus("code");
    }
  });

  return (
    <form onSubmit={onSubmit} noValidate className="flex flex-col gap-5">
      {error ? <Callout variant="danger">{error}</Callout> : null}
      <FormField label={t("code")} error={vm(errors.code?.message)} required>
        {(p) => (
          <Input
            {...p}
            {...register("code")}
            inputMode="numeric"
            autoComplete="one-time-code"
            maxLength={6}
            autoFocus
            className="text-center font-mono text-lg tracking-[0.5em]"
          />
        )}
      </FormField>
      <Button type="submit" size="lg" loading={isSubmitting} className="w-full">
        {isSubmitting ? t("verifying") : t("verify")}
      </Button>
      <Button variant="link" onClick={onRestart} className="self-center">
        {t("useDifferentAccount")}
      </Button>
    </form>
  );
}
