"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import {
  Check,
  DatabaseBackup,
  Globe,
  KeyRound,
  Landmark,
  Library,
  ListChecks,
  Mail,
  PlugZap,
  UserCog,
  type LucideIcon,
} from "lucide-react";
import { useTranslations } from "next-intl";
import { useCallback, useState } from "react";
import { FormProvider, useForm, type FieldPath } from "react-hook-form";
import { z } from "@/lib/zod";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { InstitutionFields } from "@/features/institution/institution-fields";
import {
  emptyInstitution,
  fromSettingsData,
  INSTITUTION_SERVER_FIELDS,
  toSettingsData,
} from "@/features/institution/institution-form-model";
import { SETUP_LAST_DRAFT_STEP, type SetupDraft } from "@/lib/api/config-types";
import { isApiError } from "@/lib/api/errors";
import { setupApi } from "@/lib/api/endpoints";
import type { SetupResult } from "@/lib/api/types";
import { rememberEnrolmentToken } from "@/lib/mfa-handoff";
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
import { CatalogueStep, SummaryStep } from "./setup-finish";
import { BackupStep, MailStep, MawStep, RorLookup, SiteStep, StepFooter, type SaveDraft } from "./setup-steps";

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

/**
 * Steps (agent-protocol §9.8): 0 token · 1 institution · 2 domain & TLS · 3 e-mail · 4 MAW · 5 backup policy ·
 * 6 first administrator → complete · 7 catalogue report · 8 summary and first backup.
 */
const STEP = { token: 0, institution: 1, site: 2, mail: 3, maw: 4, backup: 5, admin: 6, catalogue: 7, summary: 8 } as const;

/** Which step owns a problem code returned by POST /setup/complete. */
const STEP_FOR_CODE: Record<string, number> = {
  setup_token_invalid: STEP.token,
  unsupported_locale: STEP.institution,
  default_locale_not_required: STEP.institution,
  missing_required_translation: STEP.institution,
  password_too_short: STEP.admin,
  password_too_long: STEP.admin,
  password_too_simple: STEP.admin,
  password_contains_email: STEP.admin,
  email_taken: STEP.admin,
};

/** Draft sections that may be skipped, shown on their step. */
const SKIPPABLE_STEP: Record<string, number> = { mail: STEP.mail, maw: STEP.maw };

export function SetupWizard() {
  const t = useTranslations("setup");
  const ta = useTranslations("adminAccount");
  const tc = useTranslations("common");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const [step, setStep] = useState<number>(STEP.token);
  const [draft, setDraft] = useState<SetupDraft | null>(null);
  const [resumed, setResumed] = useState(false);
  const [done, setDone] = useState<SetupResult | null>(null);
  const [serverError, setServerError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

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
    getValues,
    setValue,
    formState: { errors, isSubmitting },
  } = form;

  const steps: { title: string; description: string; icon: LucideIcon }[] = [
    { title: t("tokenStep"), description: t("tokenStepDescription"), icon: KeyRound },
    { title: t("institutionStep"), description: t("institutionStepDescription"), icon: Landmark },
    { title: t("siteStep"), description: t("siteStepDescription"), icon: Globe },
    { title: t("mailStep"), description: t("mailStepDescription"), icon: Mail },
    { title: t("mawStep"), description: t("mawStepDescription"), icon: PlugZap },
    { title: t("backupStep"), description: t("backupStepDescription"), icon: DatabaseBackup },
    { title: t("adminStep"), description: t("adminStepDescription"), icon: UserCog },
    { title: t("catalogueStep"), description: t("catalogueStepDescription"), icon: Library },
    { title: t("summaryStep"), description: t("summaryStepDescription"), icon: ListChecks },
  ];

  // The token lives only in this form's memory (never a URL or storage): every draft call sends it in the body.
  const save: SaveDraft = useCallback(
    async (update) => {
      const next = await setupApi.saveDraft({ token: getValues("token").trim(), ...update });
      setDraft(next);
      return next;
    },
    [getValues],
  );

  const go = (s: number) => {
    setServerError(null);
    setStep(s);
    window.scrollTo({ top: 0, behavior: "smooth" });
  };

  /** Step 0: verify the one-time token, then load (or start) the server-side draft and resume at its step. */
  const startWithToken = async () => {
    if (!(await trigger("token", { shouldFocus: true }))) return;
    setServerError(null);
    setBusy(true);
    try {
      const token = getValues("token").trim();
      const { valid } = await setupApi.verifyToken(token);
      if (!valid) {
        setError("token", { type: "server", message: "setupToken" }, { shouldFocus: true });
        setServerError(t("tokenRejected"));
        return;
      }
      const d = await setupApi.draft(token);
      setDraft(d);
      if (d.data.institution) setValue("institution", fromSettingsData(d.data.institution));
      const target = Math.min(Math.max(d.step, STEP.institution), SETUP_LAST_DRAFT_STEP);
      setResumed(d.step > STEP.institution);
      go(target);
    } catch (err) {
      setServerError(problem(err));
    } finally {
      setBusy(false);
    }
  };

  /** Step 1: the institution section of the draft. */
  const saveInstitution = async () => {
    if (!(await trigger("institution", { shouldFocus: true }))) return;
    setServerError(null);
    setBusy(true);
    try {
      await save({ step: STEP.site, section: "institution", data: { institution: toSettingsData(getValues("institution")) } });
      go(STEP.site);
    } catch (err) {
      setServerError(t("draftFailed", { message: problem(err) }));
    } finally {
      setBusy(false);
    }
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
      go(STEP.catalogue);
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
        ...Object.fromEntries(Object.values(INSTITUTION_SERVER_FIELDS).map((f) => [f, f as FieldPath<Values>])),
      });
      if (target !== undefined) setStep(target);
      else if (mapped) {
        const first = err.errors[0]?.field ?? "";
        setStep(first.startsWith("admin") ? STEP.admin : first.startsWith("institution") ? STEP.institution : STEP.token);
      }
    }
  }, (invalid) => {
    // A resumed draft may lack a valid institution section: show the step that owns the first error.
    if (invalid.token) go(STEP.token);
    else if (invalid.institution) go(STEP.institution);
  });

  const completed = done !== null;
  const back = (
    <Button
      type="button"
      variant="secondary"
      onClick={() => go(Math.max(STEP.token, step - 1))}
      disabled={step === STEP.token || completed || isSubmitting || busy}
    >
      {tc("back")}
    </Button>
  );
  const stepProps = { token: getValues("token").trim(), draft, save, next: () => go(step + 1), back };
  const current = steps[step];

  return (
    <div className="grid gap-8 lg:grid-cols-[16rem_minmax(0,1fr)]">
      <nav aria-label={t("stepsLabel")}>
        <ol className="flex flex-wrap gap-2 lg:flex-col lg:flex-nowrap">
          {steps.map((s, i) => {
            const state = i < step ? "done" : i === step ? "current" : "todo";
            const skipped = Object.entries(SKIPPABLE_STEP).some(([section, n]) => n === i && draft?.skipped?.includes(section));
            const Icon = s.icon;
            return (
              <li key={s.title} className="lg:flex-none">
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
                      state === "done" && !skipped && "border-success bg-success-soft text-success",
                      state === "current" && "border-accent text-accent",
                    )}
                  >
                    {state === "done" && !skipped ? <Check className="size-4" aria-hidden="true" /> : <Icon className="size-4" aria-hidden="true" />}
                  </span>
                  <span className="hidden lg:inline">
                    {s.title}
                    {skipped ? <span className="block text-xs font-normal text-muted">{t("skippedBadge")}</span> : null}
                  </span>
                  <span className="sr-only lg:hidden">{s.title}</span>
                </div>
              </li>
            );
          })}
        </ol>
      </nav>

      <FormProvider {...form}>
        <Card>
          <CardHeader>
            <p className="text-xs font-semibold tracking-wider text-accent uppercase">
              {t("stepOf", { current: step + 1, total: steps.length })}
            </p>
            <CardTitle className="text-xl">{current.title}</CardTitle>
            <CardDescription>{current.description}</CardDescription>
          </CardHeader>

          {resumed && step >= STEP.institution && step <= STEP.admin ? (
            <CardContent className="pb-0">
              <Callout variant="accent" role="status">
                {t("resumed")}
              </Callout>
            </CardContent>
          ) : null}

          {step === STEP.token || step === STEP.institution || step === STEP.admin ? (
            <form
              noValidate
              onSubmit={(e) => {
                e.preventDefault();
                if (step === STEP.token) void startWithToken();
                else if (step === STEP.institution) void saveInstitution();
                else void onSubmit(e);
              }}
            >
              <CardContent className="flex flex-col gap-6">
                {serverError ? <Callout variant="danger">{serverError}</Callout> : null}

                {step === STEP.token ? (
                  <FormField label={t("token")} hint={t("tokenHint")} error={vm(errors.token?.message)} required>
                    {(p) => <Input {...p} {...register("token")} autoComplete="off" spellCheck={false} className="font-mono" />}
                  </FormField>
                ) : null}

                {step === STEP.institution ? (
                  <div className="flex flex-col gap-6">
                    <RorLookup token={stepProps.token} />
                    <InstitutionFields applyRegionDefaults headingLevel={3} />
                    <p className="text-xs text-muted">{t("logoNote")}</p>
                  </div>
                ) : null}

                {step === STEP.admin ? (
                  <div className="grid gap-5 sm:grid-cols-2">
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
                ) : null}
              </CardContent>
              <StepFooter back={back}>
                {step === STEP.admin ? (
                  <Button type="submit" loading={isSubmitting}>
                    {isSubmitting ? t("submitting") : t("submit")}
                  </Button>
                ) : (
                  <Button type="submit" loading={busy}>
                    {tc("continue")}
                  </Button>
                )}
              </StepFooter>
            </form>
          ) : null}

          {step === STEP.site ? <SiteStep {...stepProps} /> : null}
          {step === STEP.mail ? <MailStep {...stepProps} /> : null}
          {step === STEP.maw ? <MawStep {...stepProps} /> : null}
          {step === STEP.backup ? <BackupStep {...stepProps} /> : null}
          {step === STEP.catalogue && done ? <CatalogueStep result={done} next={() => go(STEP.summary)} /> : null}
          {step === STEP.summary && done ? <SummaryStep result={done} /> : null}
        </Card>
      </FormProvider>
    </div>
  );
}
