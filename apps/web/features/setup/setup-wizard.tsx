"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import { Check, CheckCircle2, Copy, KeyRound, Landmark, Library, ShieldAlert, UserCog } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useState } from "react";
import { FormProvider, useForm, type FieldPath } from "react-hook-form";
import { z } from "@/lib/zod";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { InstitutionFields } from "@/features/institution/institution-fields";
import {
  emptyInstitution,
  INSTITUTION_SERVER_FIELDS,
  toSettingsData,
} from "@/features/institution/institution-form-model";
import { refreshPublicConfig } from "@/lib/actions";
import { isApiError } from "@/lib/api/errors";
import { setupApi } from "@/lib/api/endpoints";
import type { SetupResult } from "@/lib/api/types";
import { rememberEnrolmentToken } from "@/lib/mfa-handoff";
import { toast } from "@/components/ui/toast";
import { applyServerFieldErrors, useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { cn } from "@/lib/utils";
import {
  displayNameField,
  emailField,
  institutionSchema,
  LIMITS,
  passwordContainsEmail,
  passwordField,
  requiredText,
} from "@/lib/validation";

const schema = z
  .object({
    token: requiredText(),
    institution: institutionSchema,
    admin: z.object({
      email: emailField(),
      displayName: displayNameField(),
      password: passwordField(),
      confirm: z.string(),
    }),
  })
  .superRefine((v, ctx) => {
    if (v.admin.password !== v.admin.confirm) {
      ctx.addIssue({ code: "custom", path: ["admin", "confirm"], message: "passwordsMismatch" });
    }
    if (passwordContainsEmail(v.admin.password, v.admin.email)) {
      ctx.addIssue({ code: "custom", path: ["admin", "password"], message: "passwordContainsEmail" });
    }
  });

type Values = z.input<typeof schema>;
type Output = z.output<typeof schema>;

const STEP_FIELDS: FieldPath<Values>[][] = [["token"], ["institution"], ["admin"]];

/** Which step owns a problem code returned by POST /setup/complete. */
const STEP_FOR_CODE: Record<string, number> = {
  setup_token_invalid: 0,
  unsupported_locale: 1,
  default_locale_not_required: 1,
  missing_required_translation: 1,
  password_too_short: 2,
  password_too_long: 2,
  password_too_simple: 2,
  password_contains_email: 2,
  email_taken: 2,
};

export function SetupWizard() {
  const t = useTranslations("setup");
  const ta = useTranslations("adminAccount");
  const tc = useTranslations("common");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const [step, setStep] = useState(0);
  const [done, setDone] = useState<SetupResult | null>(null);
  const [serverError, setServerError] = useState<string | null>(null);

  const form = useForm<Values, unknown, Output>({
    resolver: zodResolver(schema),
    mode: "onTouched",
    defaultValues: {
      token: "",
      institution: emptyInstitution("TR"),
      admin: { email: "", displayName: "", password: "", confirm: "" },
    },
  });
  const {
    register,
    handleSubmit,
    trigger,
    setError,
    formState: { errors, isSubmitting },
  } = form;

  const steps = [
    { title: t("tokenStep"), description: t("tokenStepDescription"), icon: KeyRound },
    { title: t("institutionStep"), description: t("institutionStepDescription"), icon: Landmark },
    { title: t("adminStep"), description: t("adminStepDescription"), icon: UserCog },
  ];

  const [verifying, setVerifying] = useState(false);

  /** Step 1 checks the one-time token with the server before the institution details are entered. */
  const verifyToken = async (): Promise<boolean> => {
    setVerifying(true);
    try {
      const { valid } = await setupApi.verifyToken(form.getValues("token").trim());
      if (!valid) {
        setError("token", { type: "server", message: "setupToken" }, { shouldFocus: true });
        setServerError(t("tokenRejected"));
      }
      return valid;
    } catch (err) {
      setServerError(problem(err));
      return false;
    } finally {
      setVerifying(false);
    }
  };

  const next = async () => {
    const ok = await trigger(STEP_FIELDS[step], { shouldFocus: true });
    if (!ok) return;
    setServerError(null);
    if (step === 0 && !(await verifyToken())) return;
    setStep((s) => Math.min(s + 1, steps.length - 1));
  };

  const onSubmit = handleSubmit(async (values) => {
    setServerError(null);
    try {
      const result = await setupApi.complete({
        token: values.token.trim(),
        institution: toSettingsData(values.institution),
        admin: { email: values.admin.email, displayName: values.admin.displayName, password: values.admin.password },
      });
      // The public configuration is refreshed only when leaving this screen: refreshing it re-renders the setup
      // route, which then redirects away from the completed installation and would hide the one-time token.
      // The security page of this tab prefills the token after sign-in (it is still shown once for copying).
      if (result?.adminMfaEnrolmentToken) rememberEnrolmentToken(result.adminMfaEnrolmentToken);
      setDone(result ?? { completed: true, catalogue: null, adminMfaEnrolmentToken: null });
    } catch (err) {
      setServerError(problem(err));
      if (!isApiError(err)) return;
      const target = STEP_FOR_CODE[err.code];
      if (err.code === "setup_token_invalid") setError("token", { type: "server" });
      if (err.code.startsWith("password_")) setError("admin.password", { type: "server" });
      if (err.code === "email_taken") setError("admin.email", { type: "server" });
      const mapped = applyServerFieldErrors(err, setError, {
        token: "token",
        "admin.email": "admin.email",
        "admin.displayName": "admin.displayName",
        "admin.password": "admin.password",
        ...Object.fromEntries(
          Object.values(INSTITUTION_SERVER_FIELDS).map((f) => [f, f as FieldPath<Values>]),
        ),
      });
      if (target !== undefined) setStep(target);
      else if (mapped) {
        const first = err.errors[0]?.field ?? "";
        setStep(first.startsWith("admin") ? 2 : first.startsWith("institution") ? 1 : 0);
      }
    }
  });

  if (done) return <SetupDone result={done} />;

  const current = steps[step];
  return (
    <div className="grid gap-8 lg:grid-cols-[16rem_minmax(0,1fr)]">
      <nav aria-label={t("stepsLabel")}>
        <ol className="flex gap-2 lg:flex-col">
          {steps.map((s, i) => {
            const state = i < step ? "done" : i === step ? "current" : "todo";
            const Icon = s.icon;
            return (
              <li key={s.title} className="flex-1 lg:flex-none">
                <div
                  aria-current={state === "current" ? "step" : undefined}
                  className={cn(
                    "flex items-center gap-3 rounded-md border px-3 py-2.5 text-sm",
                    state === "current" && "border-accent bg-accent-soft font-medium",
                    state !== "current" && "border-border bg-surface text-muted",
                  )}
                >
                  <span
                    className={cn(
                      "flex size-7 shrink-0 items-center justify-center rounded-full border",
                      state === "done" && "border-success bg-success-soft text-success",
                      state === "current" && "border-accent text-accent",
                    )}
                  >
                    {state === "done" ? <Check className="size-4" aria-hidden="true" /> : <Icon className="size-4" aria-hidden="true" />}
                  </span>
                  <span className="hidden sm:inline">{s.title}</span>
                </div>
              </li>
            );
          })}
        </ol>
      </nav>

      <FormProvider {...form}>
        <form onSubmit={onSubmit} noValidate>
          <Card>
            <CardHeader>
              <p className="text-xs font-semibold tracking-wider text-accent uppercase">
                {t("stepOf", { current: step + 1, total: steps.length })}
              </p>
              <CardTitle className="text-xl">{current.title}</CardTitle>
              <CardDescription>{current.description}</CardDescription>
            </CardHeader>
            <CardContent className="flex flex-col gap-6">
              {serverError ? <Callout variant="danger">{serverError}</Callout> : null}

              <div hidden={step !== 0} className="flex flex-col gap-5">
                <FormField label={t("token")} hint={t("tokenHint")} error={vm(errors.token?.message)} required>
                  {(p) => (
                    <Input
                      {...p}
                      {...register("token")}
                      autoComplete="off"
                      spellCheck={false}
                      className="font-mono"
                    />
                  )}
                </FormField>
              </div>

              <div hidden={step !== 1}>
                <InstitutionFields applyRegionDefaults headingLevel={3} />
              </div>

              <div hidden={step !== 2} className="grid gap-5 sm:grid-cols-2">
                <FormField label={ta("displayName")} hint={ta("displayNameHint")} error={vm(errors.admin?.displayName?.message)} required>
                  {(p) => <Input {...p} {...register("admin.displayName")} autoComplete="name" />}
                </FormField>
                <FormField label={ta("email")} error={vm(errors.admin?.email?.message)} required>
                  {(p) => <Input {...p} {...register("admin.email")} type="email" autoComplete="email" />}
                </FormField>
                <FormField
                  label={ta("password")}
                  hint={ta("passwordHint", { passwordMin: LIMITS.passwordMin })}
                  error={vm(errors.admin?.password?.message)}
                  required
                >
                  {(p) => <Input {...p} {...register("admin.password")} type="password" autoComplete="new-password" />}
                </FormField>
                <FormField label={ta("confirmPassword")} error={vm(errors.admin?.confirm?.message)} required>
                  {(p) => <Input {...p} {...register("admin.confirm")} type="password" autoComplete="new-password" />}
                </FormField>
              </div>
            </CardContent>
            <CardFooter className="sm:justify-between">
              <Button variant="secondary" onClick={() => setStep((s) => Math.max(0, s - 1))} disabled={step === 0 || isSubmitting}>
                {tc("back")}
              </Button>
              {step < steps.length - 1 ? (
                <Button onClick={next} loading={verifying}>
                  {tc("continue")}
                </Button>
              ) : (
                <Button type="submit" loading={isSubmitting}>
                  {isSubmitting ? t("submitting") : t("submit")}
                </Button>
              )}
            </CardFooter>
          </Card>
        </form>
      </FormProvider>
    </div>
  );
}

/** Result of the installation: catalogue report, the one-time MFA enrolment token and what to do next. */
function SetupDone({ result }: { result: SetupResult }) {
  const t = useTranslations("setup");
  const tc = useTranslations("common");
  const tp = useTranslations("problem");
  const locale = useLocale();
  const [leaving, setLeaving] = useState(false);
  const { catalogue, adminMfaEnrolmentToken: token } = result;
  /** Refreshes the cached public configuration (setup gate), then loads the sign-in page in full. */
  const toLogin = async () => {
    setLeaving(true);
    await refreshPublicConfig().catch(() => undefined);
    // A full page load on purpose (as in session-expiry.ts): the refreshed route of this page redirects away.
    const target = new URL(`/${locale}/auth/login`, window.location.origin);
    target.searchParams.set("returnTo", "/panel/account/security");
    window.location.assign(target.href);
  };
  const copy = async () => {
    if (!token) return;
    try {
      await navigator.clipboard.writeText(token);
      toast.success(tc("copied"));
    } catch {
      // Clipboard unavailable: the token stays visible and selectable.
    }
  };
  return (
    <Card className="mx-auto max-w-2xl">
      <CardContent className="flex flex-col gap-6 py-8">
        <div className="flex flex-col items-center gap-3 text-center">
          <span className="flex size-12 items-center justify-center rounded-full bg-success-soft text-success">
            <CheckCircle2 className="size-6" aria-hidden="true" />
          </span>
          <h2 className="font-serif text-2xl font-semibold">{t("doneTitle")}</h2>
          <p className="max-w-md text-sm leading-6 text-muted">{t("doneBody")}</p>
        </div>

        <section aria-labelledby="setup-catalogue" className="flex flex-col gap-2 rounded-md border border-border p-4">
          <h3 id="setup-catalogue" className="flex items-center gap-2 text-sm font-semibold">
            <Library className="size-4 text-muted" aria-hidden="true" />
            {t("catalogueTitle")}
          </h3>
          {!catalogue ? (
            <p className="text-sm text-muted">{t("catalogueMissing")}</p>
          ) : catalogue.error ? (
            <Callout variant="warning">
              <p>{tp("catalogue_install_failed")}</p>
              <p>{t("catalogueError")}</p>
            </Callout>
          ) : (
            <>
              <p className="text-sm text-muted">{t("catalogueRegion", { region: catalogue.region })}</p>
              <p className="text-sm">{t("catalogueSummary", { installed: catalogue.installed, skipped: catalogue.skipped })}</p>
              {catalogue.failed.length > 0 ? (
                <Callout variant="warning">
                  <p className="break-words">{t("catalogueFailed", { codes: catalogue.failed.join(", ") })}</p>
                </Callout>
              ) : null}
            </>
          )}
        </section>

        <section aria-labelledby="setup-enrolment" className="flex flex-col gap-3 rounded-md border border-warning/40 bg-warning-soft p-4">
          <h3 id="setup-enrolment" className="flex items-center gap-2 text-sm font-semibold">
            <ShieldAlert className="size-4 text-warning" aria-hidden="true" />
            {t("enrolmentTitle")}
          </h3>
          {token ? (
            <>
              <p className="text-sm leading-6">{t("enrolmentWarning")}</p>
              <div className="flex flex-col gap-1.5">
                <p id="setup-enrolment-label" className="text-xs font-medium text-muted">
                  {t("enrolmentLabel")}
                </p>
                <div className="flex items-center gap-2">
                  <code
                    aria-labelledby="setup-enrolment-label"
                    className="min-w-0 flex-1 rounded-md border border-border bg-surface px-3 py-2 font-mono text-sm break-all select-all"
                  >
                    {token}
                  </code>
                  <Button variant="secondary" size="icon" onClick={copy} aria-label={t("copyToken")}>
                    <Copy aria-hidden="true" />
                  </Button>
                </div>
              </div>
            </>
          ) : (
            <p className="text-sm leading-6">{t("enrolmentMissing")}</p>
          )}
        </section>

        <section aria-labelledby="setup-next" className="flex flex-col gap-2">
          <h3 id="setup-next" className="text-sm font-semibold">
            {t("nextStepsTitle")}
          </h3>
          <ol className="list-decimal space-y-1 ps-5 text-sm leading-6">
            <li>{t("nextStep1")}</li>
            <li>{t("nextStep2")}</li>
            <li>{t("nextStep3")}</li>
          </ol>
        </section>

        <div className="flex justify-center">
          <Button size="lg" onClick={toLogin} loading={leaving}>
            {t("goToMfaSetup")}
          </Button>
        </div>
      </CardContent>
    </Card>
  );
}
