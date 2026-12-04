"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import { KeyRound, MailCheck } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { useForm } from "react-hook-form";
import { z } from "@/lib/zod";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { Link } from "@/i18n/navigation";
import { authApi } from "@/lib/api/endpoints";
import { useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { emailField } from "@/lib/validation";
import { AuthCard } from "./auth-card";

const schema = z.object({ email: emailField() });

export function ForgotForm() {
  const t = useTranslations("auth");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const [sent, setSent] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const {
    register,
    handleSubmit,
    formState: { errors, isSubmitting },
  } = useForm<z.input<typeof schema>, unknown, z.output<typeof schema>>({
    resolver: zodResolver(schema),
    defaultValues: { email: "" },
  });

  const back = (
    <Link href="/auth/login" className="text-accent underline-offset-4 hover:underline">
      {t("backToLogin")}
    </Link>
  );

  if (sent) {
    return (
      <AuthCard icon={MailCheck} title={t("forgotSentTitle")} description={t("forgotSentBody")} footer={back}>
        {null}
      </AuthCard>
    );
  }

  const onSubmit = handleSubmit(async ({ email }) => {
    setError(null);
    try {
      // Always 202: the server never reveals whether the address exists.
      await authApi.forgotPassword(email);
      setSent(true);
    } catch (e) {
      setError(problem(e));
    }
  });

  return (
    <AuthCard icon={KeyRound} title={t("forgotTitle")} description={t("forgotDescription")} footer={back}>
      <form onSubmit={onSubmit} noValidate className="flex flex-col gap-5">
        {error ? <Callout variant="danger">{error}</Callout> : null}
        <FormField label={t("email")} error={vm(errors.email?.message)} required>
          {(p) => <Input {...p} {...register("email")} type="email" autoComplete="email" autoFocus />}
        </FormField>
        <Button type="submit" size="lg" loading={isSubmitting} className="w-full">
          {isSubmitting ? t("sending") : t("sendLink")}
        </Button>
      </form>
    </AuthCard>
  );
}
