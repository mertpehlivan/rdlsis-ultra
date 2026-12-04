"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import { Copy, Mail, ShieldCheck, Smartphone } from "lucide-react";
import { useTranslations } from "next-intl";
import QRCode from "qrcode";
import { useState, useTransition } from "react";
import { useForm } from "react-hook-form";
import { z } from "@/lib/zod";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { toast } from "@/components/ui/toast";
import { useRouter } from "@/i18n/navigation";
import { authApi } from "@/lib/api/endpoints";
import { isApiError } from "@/lib/api/errors";
import { forgetEnrolmentToken, useRememberedEnrolmentToken } from "@/lib/mfa-handoff";
import { useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { otpField, requiredText } from "@/lib/validation";

const codeSchema = z.object({ code: otpField() });
const startSchema = z.object({ password: requiredText(), enrolmentToken: z.string().trim() });

interface Staged {
  secret: string;
  qr: string;
}

function groupSecret(secret: string) {
  return secret.replace(/(.{4})/g, "$1 ").trim();
}

export interface MfaSetupProps {
  enabled: boolean;
  /** The server requires MFA for this account (privileged): the setup needs an enrolment token (M5). */
  tokenRequired: boolean;
  /** Token from the e-mailed link (/panel/security/mfa/{token}). */
  linkToken?: string | null;
}

export function MfaSetup({ enabled, tokenRequired, linkToken = null }: MfaSetupProps) {
  const t = useTranslations("security");
  if (enabled) {
    return (
      <Card>
        <CardContent className="flex items-start gap-4 py-6">
          <span className="flex size-10 shrink-0 items-center justify-center rounded-full bg-success-soft text-success">
            <ShieldCheck className="size-5" aria-hidden="true" />
          </span>
          <div className="flex flex-col gap-1">
            <h2 className="font-serif text-lg font-semibold">{t("enabledTitle")}</h2>
            <p className="text-sm text-muted">{t("enabledBody")}</p>
          </div>
        </CardContent>
      </Card>
    );
  }
  return <MfaEnrolment tokenRequired={tokenRequired} linkToken={linkToken} />;
}

function MfaEnrolment({ tokenRequired, linkToken }: { tokenRequired: boolean; linkToken: string | null }) {
  const t = useTranslations("security");
  const problem = useProblemMessage();
  const [staged, setStaged] = useState<Staged | null>(null);
  const [error, setError] = useState<string | null>(null);

  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("mfaTitle")}</CardTitle>
        <CardDescription>{t("mfaDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-6">
        {error ? <Callout variant="danger">{error}</Callout> : null}
        {!staged ? (
          <StartForm
            tokenRequired={tokenRequired}
            linkToken={linkToken}
            onError={(e) => setError(e === null ? null : problem(e))}
            onStaged={setStaged}
          />
        ) : (
          <ConfirmCode staged={staged} onError={(e) => setError(e === null ? null : problem(e))} />
        )}
      </CardContent>
    </Card>
  );
}

/** Step 1: re-authenticate with the password (and the enrolment token for privileged accounts). */
function StartForm({
  tokenRequired,
  linkToken,
  onError,
  onStaged,
}: {
  tokenRequired: boolean;
  linkToken: string | null;
  onError: (error: unknown) => void;
  onStaged: (staged: Staged) => void;
}) {
  const t = useTranslations("security");
  const vm = useValidationMessage();
  const remembered = useRememberedEnrolmentToken();
  const prefill = linkToken ?? remembered ?? "";
  // A 403 mfa_enrolment_token_required reveals the field even when the session did not announce it.
  const [needsToken, setNeedsToken] = useState(tokenRequired);
  const [sending, setSending] = useState(false);
  const [sent, setSent] = useState(false);
  const {
    register,
    handleSubmit,
    getValues,
    setError,
    setFocus,
    formState: { errors, isSubmitting },
  } = useForm<z.input<typeof startSchema>, unknown, z.output<typeof startSchema>>({
    resolver: zodResolver(startSchema),
    defaultValues: { password: "", enrolmentToken: prefill },
    values: { password: "", enrolmentToken: prefill },
    resetOptions: { keepDirtyValues: true },
  });
  const showToken = needsToken || prefill !== "";

  const onSubmit = handleSubmit(async ({ password, enrolmentToken }) => {
    onError(null);
    if (needsToken && !enrolmentToken) {
      setError("enrolmentToken", { type: "required", message: "required" }, { shouldFocus: true });
      return;
    }
    try {
      const setup = await authApi.mfaSetup({ password, enrolmentToken: enrolmentToken || null });
      const qr = await QRCode.toDataURL(setup.otpauthUri, { margin: 1, width: 224, errorCorrectionLevel: "M" });
      onStaged({ secret: setup.secret, qr });
    } catch (e) {
      onError(e);
      if (!isApiError(e)) return;
      if (e.code === "mfa_enrolment_token_required") {
        setNeedsToken(true);
        setError("enrolmentToken", { type: "server", message: "required" }, { shouldFocus: true });
      } else if (e.code === "mfa_enrolment_token_invalid") {
        setError("enrolmentToken", { type: "server", message: "invalid" }, { shouldFocus: true });
      } else if (e.code === "password_incorrect") {
        setError("password", { type: "server", message: "invalid" }, { shouldFocus: true });
      }
    }
  });

  /** Sends the one-time enrolment link to the account's e-mail address (needs the password too). */
  const sendToken = async () => {
    const password = getValues("password");
    if (!password) {
      setError("password", { type: "required", message: "required" });
      setFocus("password");
      onError(null);
      return;
    }
    setSending(true);
    onError(null);
    try {
      await authApi.mfaEnrolmentToken(password);
      setSent(true);
      toast.success(t("tokenSent"));
    } catch (e) {
      onError(e);
      if (isApiError(e) && e.code === "password_incorrect") setError("password", { type: "server", message: "invalid" });
    } finally {
      setSending(false);
    }
  };

  return (
    <form onSubmit={onSubmit} noValidate className="flex max-w-xl flex-col gap-5">
      {needsToken && !prefill ? <Callout variant="info">{t("tokenRequiredNotice")}</Callout> : null}
      {linkToken ? <Callout variant="info">{t("tokenFromLink")}</Callout> : null}
      {!linkToken && remembered ? <Callout variant="info">{t("tokenFromSetup")}</Callout> : null}
      {sent ? (
        <Callout variant="success" role="status">
          {t("tokenSent")}
        </Callout>
      ) : null}
      <FormField label={t("passwordLabel")} hint={t("passwordHint")} error={vm(errors.password?.message)} required>
        {(p) => <Input {...p} {...register("password")} type="password" autoComplete="current-password" />}
      </FormField>
      {showToken ? (
        <FormField label={t("tokenLabel")} hint={t("tokenHint")} error={vm(errors.enrolmentToken?.message)} required={needsToken}>
          {(p) => <Input {...p} {...register("enrolmentToken")} autoComplete="off" spellCheck={false} className="font-mono" />}
        </FormField>
      ) : null}
      <div className="flex flex-wrap gap-2">
        <Button type="submit" loading={isSubmitting}>
          <Smartphone aria-hidden="true" />
          {isSubmitting ? t("starting") : t("start")}
        </Button>
        {showToken && !linkToken ? (
          <Button variant="secondary" onClick={sendToken} loading={sending}>
            <Mail aria-hidden="true" />
            {sending ? t("sendingToken") : t("sendToken")}
          </Button>
        ) : null}
      </div>
    </form>
  );
}

/** Step 2: scan the secret and confirm it with a current code. */
function ConfirmCode({ staged, onError }: { staged: Staged; onError: (error: unknown) => void }) {
  const t = useTranslations("security");
  const tc = useTranslations("common");
  const vm = useValidationMessage();
  const router = useRouter();
  const [, startTransition] = useTransition();
  const {
    register,
    handleSubmit,
    resetField,
    setFocus,
    formState: { errors, isSubmitting },
  } = useForm<z.input<typeof codeSchema>, unknown, z.output<typeof codeSchema>>({
    resolver: zodResolver(codeSchema),
    defaultValues: { code: "" },
  });

  const copySecret = async () => {
    try {
      await navigator.clipboard.writeText(staged.secret);
      toast.success(tc("copied"));
    } catch {
      // Clipboard may be unavailable (permissions); the secret stays visible for manual entry.
    }
  };

  const onSubmit = handleSubmit(async ({ code }) => {
    onError(null);
    try {
      await authApi.mfaEnable(code);
      forgetEnrolmentToken();
      toast.success(t("enabled"));
      // Leaves the token URL of the e-mailed link and reloads the session state (mfaEnabled, banner).
      startTransition(() => {
        router.replace("/panel/account/security");
        router.refresh();
      });
    } catch (e) {
      onError(e);
      resetField("code");
      setFocus("code");
    }
  });

  return (
    <div className="grid gap-8 md:grid-cols-[auto_minmax(0,1fr)]">
      <div className="flex flex-col items-center gap-3">
        {/* The QR image is generated locally from the otpauth URI; it never leaves the browser. */}
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img src={staged.qr} alt={t("qrAlt")} width={224} height={224} className="rounded-md border border-border bg-white p-2" />
      </div>
      <div className="flex min-w-0 flex-col gap-5">
        <p className="text-sm leading-6">{t("step1")}</p>
        <div className="flex flex-col gap-2">
          <p className="text-sm text-muted">{t("manualEntry")}</p>
          <div className="flex items-center gap-2">
            <code
              aria-label={t("secretLabel")}
              className="min-w-0 flex-1 rounded-md border border-border bg-surface-2 px-3 py-2 font-mono text-sm tracking-wider break-all"
            >
              {groupSecret(staged.secret)}
            </code>
            <Button variant="secondary" size="icon" onClick={copySecret} aria-label={t("copySecret")}>
              <Copy aria-hidden="true" />
            </Button>
          </div>
        </div>
        <form onSubmit={onSubmit} noValidate className="flex flex-col gap-4">
          <p className="text-sm leading-6">{t("step2")}</p>
          <FormField label={t("code")} hint={t("replayHint")} error={vm(errors.code?.message)} required>
            {(p) => (
              <Input
                {...p}
                {...register("code")}
                inputMode="numeric"
                autoComplete="one-time-code"
                maxLength={6}
                className="max-w-48 text-center font-mono text-lg tracking-[0.4em]"
              />
            )}
          </FormField>
          <div>
            <Button type="submit" loading={isSubmitting}>
              {isSubmitting ? t("enabling") : t("enable")}
            </Button>
          </div>
        </form>
      </div>
    </div>
  );
}
