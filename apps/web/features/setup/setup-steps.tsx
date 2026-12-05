"use client";

import { useQuery } from "@tanstack/react-query";
import { CheckCircle2, ExternalLink, Search, XCircle } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useEffect, useId, useRef, useState, type ReactNode } from "react";
import { useFormContext } from "react-hook-form";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { CardContent, CardFooter } from "@/components/ui/card";
import { Checkbox } from "@/components/ui/checkbox";
import { FieldGroup, FormField } from "@/components/ui/form-field";
import { Input, Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import {
  MailFields,
  MailTestOutcome,
  MawFields,
  MawTestOutcome,
  SecretField,
  mailErrors,
  mailFormFrom,
  mailPayload,
  mawErrors,
  mawFormFrom,
  mawPayload,
  type MailForm,
  type MawForm,
} from "@/features/system/config-app";
import { ConfigJobView, RenderView, SiteTlsFields, type SiteTlsValues } from "@/features/system/config-shared";
import { ErrorExplanation } from "@/features/system/shared";
import type {
  ConfigPreview,
  DnsCheckResult,
  InfraSettings,
  MailTestResult,
  MawTestResult,
  RorItem,
  SetupDraft,
  SetupDraftUpdate,
  SetupOffsiteDraft,
  SiteSettings,
  TlsSettings,
} from "@/lib/api/config-types";
import { setupApi } from "@/lib/api/endpoints";
import { TERMINAL_JOB_STATES } from "@/lib/api/system-types";
import {
  RETENTION_MAX,
  RETENTION_MIN,
  isEmailAddress,
  isHhmm,
  siteOrigin,
  toInfraDocument,
  toInfraForm,
  validateSiteTls,
} from "@/lib/config-settings";
import { useProblemMessage } from "@/lib/use-messages";
import type { InstitutionFormValues } from "@/lib/validation";

/** Saves a draft section (PUT setup/draft) and returns the new draft. */
export type SaveDraft = (update: Omit<SetupDraftUpdate, "token">) => Promise<SetupDraft>;

export interface StepProps {
  token: string;
  draft: SetupDraft | null;
  save: SaveDraft;
  next: () => void;
  back: ReactNode;
}

export function StepFooter({ back, children }: { back: ReactNode; children: ReactNode }) {
  return (
    <CardFooter className="flex-wrap gap-2 sm:justify-between">
      {back}
      <div className="flex flex-wrap gap-2">{children}</div>
    </CardFooter>
  );
}

/** Polls `POST setup/job` (token or finish ticket) every 3 s until the job ends. */
export function useSetupJob(auth: { token: string } | { ticket: string } | null, jobId: string | null) {
  return useQuery({
    queryKey: ["setup", "job", jobId],
    queryFn: () => setupApi.job(auth as { token: string }, jobId as string),
    enabled: auth !== null && jobId !== null,
    refetchInterval: (q) => (q.state.data && TERMINAL_JOB_STATES.includes(q.state.data.state) ? false : 3_000),
  });
}

function CheckLine({ ok, children }: { ok: boolean; children: ReactNode }) {
  return (
    <p role="status" className={ok ? "inline-flex items-start gap-1.5 text-sm text-success" : "inline-flex items-start gap-1.5 text-sm text-danger"}>
      {ok ? <CheckCircle2 className="mt-0.5 size-4 shrink-0" aria-hidden="true" /> : <XCircle className="mt-0.5 size-4 shrink-0" aria-hidden="true" />}
      <span>{children}</span>
    </p>
  );
}

/* ---------- 1: ROR lookup inside the institution step ---------- */

/** Searches ROR (≤ 10 entries) and fills the ROR ID and the name fields of the institution form. */
export function RorLookup({ token }: { token: string }) {
  const t = useTranslations("setup.ror");
  const problem = useProblemMessage();
  const { setValue, getValues } = useFormContext<{ institution: InstitutionFormValues }>();
  const [query, setQuery] = useState("");
  const [items, setItems] = useState<RorItem[] | null>(null);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [applied, setApplied] = useState<string | null>(null);

  const search = async () => {
    if (query.trim().length < 2) return;
    setPending(true);
    setError(null);
    setApplied(null);
    try {
      setItems((await setupApi.ror(token, query.trim())).items);
    } catch (e) {
      setItems(null);
      setError(problem(e));
    } finally {
      setPending(false);
    }
  };

  const use = (item: RorItem) => {
    const opts = { shouldDirty: true, shouldValidate: true } as const;
    setValue("institution.rorId", item.id, opts);
    // ROR's display name is English when no English label is given.
    const names = { tr: item.names?.tr, en: item.names?.en || item.name, az: item.names?.az };
    for (const [l, name] of Object.entries(names) as ["tr" | "en" | "az", string | null | undefined][]) {
      if (name) setValue(`institution.name.${l}`, name, opts);
    }
    if (item.acronym && !getValues("institution.shortName")) setValue("institution.shortName", item.acronym, opts);
    setApplied(item.name);
    setItems(null);
  };

  return (
    <section aria-labelledby="ror-title" className="flex flex-col gap-3 rounded-md border border-border bg-surface-2 p-4">
      <h3 id="ror-title" className="text-sm font-semibold">
        {t("title")}
      </h3>
      <p className="text-xs leading-5 text-muted">{t("hint")}</p>
      <div className="flex flex-wrap items-end gap-2">
        <FormField label={t("query")} className="min-w-64 flex-1">
          {(field) => (
            <Input
              {...field}
              value={query}
              autoComplete="off"
              onChange={(e) => setQuery(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter") {
                  e.preventDefault();
                  void search();
                }
              }}
            />
          )}
        </FormField>
        <Button type="button" variant="secondary" loading={pending} onClick={() => void search()} disabled={query.trim().length < 2}>
          <Search aria-hidden="true" />
          {t("search")}
        </Button>
      </div>
      {error ? <Callout variant="warning">{error}</Callout> : null}
      {applied ? <CheckLine ok>{t("applied", { name: applied })}</CheckLine> : null}
      {items ? (
        items.length === 0 ? (
          <p className="text-sm text-muted">{t("noResults")}</p>
        ) : (
          <ul aria-label={t("results")} className="flex flex-col divide-y divide-border rounded-md border border-border bg-surface">
            {items.map((item) => (
              <li key={item.id} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 text-sm">
                <div className="flex min-w-0 flex-col">
                  <span className="font-medium">
                    {item.name}
                    {item.acronym ? <span className="text-muted">{` (${item.acronym})`}</span> : null}
                  </span>
                  <span className="font-mono text-xs break-all text-muted">
                    {item.id}
                    {item.country ? ` · ${item.country}` : ""}
                  </span>
                </div>
                <Button type="button" size="sm" variant="secondary" onClick={() => use(item)}>
                  {t("use")}
                </Button>
              </li>
            ))}
          </ul>
        )
      ) : null}
    </section>
  );
}

/* ---------- 2: domain & TLS ---------- */

const SITE_KEYS = ["domain", "additionalDomains", "ipAccess", "tlsMode", "acmeEmail", "acmeCa", "acmeDirectory", "acmeCaRoot", "trustedProxies"] as const;

function pickSite(f: ReturnType<typeof toInfraForm>): SiteTlsValues {
  return Object.fromEntries(SITE_KEYS.map((k) => [k, f[k]])) as unknown as SiteTlsValues;
}

function initialSite(draft: SetupDraft | null): SiteTlsValues {
  const saved = draft?.data.site;
  if (saved) return pickSite(toInfraForm({ site: saved.site, tls: saved.tls } as InfraSettings));
  const infra = draft?.infra?.settings ?? null;
  const f = pickSite(toInfraForm(infra));
  // The wizard keeps the panel reachable on the server address while the domain is switched.
  return { ...f, ipAccess: true, tlsMode: infra?.site?.domain ? f.tlsMode : "acme" };
}

function siteDocument(v: SiteTlsValues): { site: SiteSettings; tls: TlsSettings } {
  const doc = toInfraDocument({ ...toInfraForm(null), ...v });
  return { site: doc.site, tls: doc.tls };
}

const REDIRECT_SECONDS = 5;

export function SiteStep({ token, draft, save, next, back }: StepProps) {
  const t = useTranslations("setup");
  const tc = useTranslations("common");
  const tp = useTranslations("system.config.problems");
  const tv = useTranslations("system.config.preview");
  const problem = useProblemMessage();
  const locale = useLocale();
  const [values, setValues] = useState<SiteTlsValues>(() => initialSite(draft));
  const [touched, setTouched] = useState(false);
  const [dns, setDns] = useState<DnsCheckResult | null>(null);
  const [preview, setPreview] = useState<(ConfigPreview & { doc: { site: SiteSettings; tls: TlsSettings } }) | null>(null);
  const [job, setJob] = useState<{ jobId: string; version: number } | null>(null);
  const [busy, setBusy] = useState<"dns" | "preview" | "apply" | "next" | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [skipping, setSkipping] = useState(false);
  const [stay, setStay] = useState(false);
  const [countdown, setCountdown] = useState<number | null>(null);
  const advanced = useRef(false);
  const timer = useRef<number | null>(null);

  const agentConfigured = draft?.host?.agentConfigured ?? true;
  const serverIp = draft?.host?.serverIp ?? null;
  const doc = siteDocument(values);
  const errors = validateSiteTls(doc);
  const domainMissing = doc.site.domain === "";
  const invalid = Object.keys(errors).length > 0 || domainMissing;
  const fieldError = (path: string) => {
    if (!touched) return undefined;
    if (path === "site.domain" && domainMissing) return t("site.domainRequired");
    const code = errors[path];
    return code ? tp(code as "invalid") : undefined;
  };
  const alreadyApplied = Boolean(draft?.checks?.tls?.ok && draft?.data.site);

  const polled = useSetupJob(job ? { token } : null, job?.jobId ?? null);
  const jobState = polled.data?.state ?? (job ? "QUEUED" : null);
  const succeeded = jobState === "SUCCEEDED";
  const origin = siteOrigin(preview?.doc.site.domain ?? doc.site.domain);
  const moves = succeeded && origin !== null && typeof window !== "undefined" && origin !== window.location.origin;

  const change = (patch: Partial<SiteTlsValues>) => {
    setValues((v) => ({ ...v, ...patch }));
    setPreview(null);
    setError(null);
    if ("domain" in patch) setDns(null);
  };

  const run = async (kind: "dns" | "preview" | "apply" | "next", fn: () => Promise<void>) => {
    setBusy(kind);
    setError(null);
    try {
      await fn();
    } catch (e) {
      setError(problem(e));
    } finally {
      setBusy(null);
    }
  };

  const target = origin ? new URL(`/${locale}/setup`, origin).href : null;

  // After a successful apply: remember the step, then move to the new origin (the token is entered again there).
  useEffect(() => {
    if (!succeeded || advanced.current) return;
    advanced.current = true;
    void save({ step: 3 }).catch(() => undefined);
    if (!moves || !target) return;
    let left = REDIRECT_SECONDS;
    timer.current = window.setInterval(() => {
      left -= 1;
      setCountdown(left);
      if (left <= 0 && timer.current !== null) {
        window.clearInterval(timer.current);
        timer.current = null;
        window.location.assign(target);
      }
    }, 1000);
  }, [succeeded, moves, save, target]);

  useEffect(
    () => () => {
      if (timer.current !== null) window.clearInterval(timer.current);
    },
    [],
  );

  const stayHere = () => {
    if (timer.current !== null) window.clearInterval(timer.current);
    timer.current = null;
    setStay(true);
    next();
  };

  const expected = dns ? (Array.isArray(dns.expected) ? dns.expected : dns.expected ? [dns.expected] : []) : [];
  const running = job !== null && !TERMINAL_JOB_STATES.includes(jobState ?? "");

  return (
    <>
      <CardContent className="flex flex-col gap-6">
        {!agentConfigured ? <Callout variant="warning">{t("agentMissing")}</Callout> : null}
        {serverIp ? <p className="text-sm">{t("site.serverIp", { ip: serverIp })}</p> : null}
        {alreadyApplied && !job ? <CheckLine ok>{t("site.applied")}</CheckLine> : null}

        <form
          className="flex flex-col gap-6"
          noValidate
          onSubmit={(e) => {
            e.preventDefault();
            setTouched(true);
            if (invalid) return;
            void run("preview", async () => {
              const res = await setupApi.sitePreview(token, doc.site, doc.tls);
              setPreview({ ...res, doc });
            });
          }}
        >
          <SiteTlsFields value={values} onChange={change} error={fieldError} serverIp={serverIp} disabled={running || !agentConfigured} />
          <p className="text-xs text-muted">{t("site.stagingTip")}</p>

          <div className="flex flex-col gap-2">
            <div className="flex flex-wrap gap-2">
              <Button
                type="button"
                variant="secondary"
                size="sm"
                loading={busy === "dns"}
                disabled={domainMissing || Boolean(errors["site.domain"]) || running}
                onClick={() => void run("dns", async () => setDns(await setupApi.dns(token, doc.site.domain)))}
              >
                {t("site.dnsCheck")}
              </Button>
              <Button type="submit" size="sm" loading={busy === "preview"} disabled={running || !agentConfigured}>
                {t("site.preview")}
              </Button>
            </div>
            {dns ? (
              <CheckLine ok={dns.matches}>
                {dns.matches
                  ? t("site.dnsOk", { domain: dns.domain, addresses: dns.addresses.join(", ") })
                  : t("site.dnsMismatch", {
                      addresses: dns.addresses.length > 0 ? dns.addresses.join(", ") : t("site.dnsNone"),
                      expected: expected.join(", ") || "–",
                    })}
              </CheckLine>
            ) : null}
          </div>
        </form>

        {error ? <Callout variant="danger">{error}</Callout> : null}

        {preview && !job ? (
          <section aria-labelledby="site-preview-title" className="flex flex-col gap-4 rounded-md border border-border p-4">
            <h3 id="site-preview-title" className="font-semibold">
              {tv("title", { version: preview.version })}
            </h3>
            <p className="text-xs text-muted">{t("site.previewHint")}</p>
            <RenderView render={preview.render} />
            <div>
              <Button
                type="button"
                loading={busy === "apply"}
                disabled={!preview.render.valid}
                onClick={() =>
                  void run("apply", async () => {
                    await save({ step: 2, section: "site", data: { site: preview.doc } });
                    const res = await setupApi.siteApply(token, preview.doc.site, preview.doc.tls, preview.render.baseSha256);
                    advanced.current = false;
                    setJob(res);
                  })
                }
              >
                {t("site.apply")}
              </Button>
            </div>
          </section>
        ) : null}

        {job ? (
          <div className="flex flex-col gap-3 rounded-md border border-border p-4">
            {running ? <p className="text-sm text-muted">{t("site.applying")}</p> : null}
            <ConfigJobView
              version={job.version}
              job={{
                state: jobState ?? "QUEUED",
                steps: polled.data?.steps ?? [],
                errorCode: polled.data?.errorCode ?? null,
                errorDetail: polled.data?.errorDetail ?? null,
                result: polled.data?.result ?? null,
              }}
            />
            {polled.isError ? <ErrorExplanation error={polled.error} variant="warning" /> : null}
            {succeeded && moves && origin ? (
              <div className="flex flex-col gap-2">
                <CheckLine ok>{t("site.live", { url: origin })}</CheckLine>
                <p className="text-sm">{t("site.redirectNote")}</p>
                {!stay ? (
                  <p role="status" className="text-sm text-muted">
                    {t("site.redirectIn", { seconds: Math.max(countdown ?? REDIRECT_SECONDS, 0) })}
                  </p>
                ) : null}
                {stay ? <p className="text-sm text-muted">{t("site.stayHere")}</p> : null}
                <div className="flex flex-wrap gap-2">
                  <Button asChild size="sm">
                    <a href={target ?? origin}>
                      <ExternalLink aria-hidden="true" />
                      {t("site.go")}
                    </a>
                  </Button>
                  <Button
                    type="button"
                    size="sm"
                    variant="secondary"
                    onClick={stayHere}
                  >
                    {t("site.continueHere")}
                  </Button>
                </div>
                <p className="text-xs text-muted">{t("site.notReachable")}</p>
              </div>
            ) : null}
            {job && TERMINAL_JOB_STATES.includes(jobState ?? "") && !succeeded ? (
              <div>
                <Button
                  type="button"
                  size="sm"
                  variant="secondary"
                  onClick={() => {
                    setJob(null);
                    setPreview(null);
                  }}
                >
                  {t("site.preview")}
                </Button>
              </div>
            ) : null}
          </div>
        ) : null}

        {skipping ? (
          <Callout
            variant="warning"
            action={
              <div className="flex flex-wrap gap-2">
                <Button type="button" size="sm" variant="secondary" loading={busy === "next"} onClick={() => void run("next", async () => {
                  await save({ step: 3 });
                  next();
                })}>
                  {t("site.skipConfirm")}
                </Button>
                <Button type="button" size="sm" variant="ghost" onClick={() => setSkipping(false)}>
                  {tc("cancel")}
                </Button>
              </div>
            }
          >
            {t("site.skipWarning")}
          </Callout>
        ) : null}
      </CardContent>
      <StepFooter back={back}>
        {!skipping && !running && !(succeeded && moves) ? (
          <Button type="button" variant="ghost" onClick={() => setSkipping(true)}>
            {t("site.skip")}
          </Button>
        ) : null}
        <Button
          type="button"
          disabled={!(alreadyApplied || succeeded) || running}
          loading={busy === "next" && !skipping}
          onClick={() =>
            void run("next", async () => {
              await save({ step: 3 });
              next();
            })
          }
        >
          {tc("continue")}
        </Button>
      </StepFooter>
    </>
  );
}

/* ---------- 3: e-mail ---------- */

export function MailStep({ token, draft, save, next, back }: StepProps) {
  const t = useTranslations("setup");
  const tc = useTranslations("common");
  const ta = useTranslations("system.config.app");
  const problem = useProblemMessage();
  const saved = draft?.data.mail ?? null;
  const [f, setF] = useState<MailForm>(() => mailFormFrom(saved));
  const [touched, setTouched] = useState(false);
  const [to, setTo] = useState("");
  const [testTouched, setTestTouched] = useState(false);
  const [result, setResult] = useState<MailTestResult | null>(null);
  const [busy, setBusy] = useState<"test" | "next" | "skip" | null>(null);
  const [error, setError] = useState<string | null>(null);
  const errors = mailErrors(f);
  const invalid = Object.keys(errors).length > 0;
  const shown = touched ? Object.fromEntries(Object.entries(errors).map(([k, v]) => [k, ta(v)])) : {};
  const toProblem = to.trim() === "" ? "required" : !isEmailAddress(to.trim()) ? "emailInvalid" : null;
  const check = draft?.checks?.smtp ?? null;

  const act = async (kind: "test" | "next" | "skip", fn: () => Promise<void>) => {
    setBusy(kind);
    setError(null);
    try {
      await fn();
    } catch (e) {
      setError(problem(e));
    } finally {
      setBusy(null);
    }
  };

  return (
    <>
      <CardContent className="flex flex-col gap-6">
        <Badge variant="outline" className="w-fit">
          {t("optional")}
        </Badge>
        <MailFields value={f} onChange={(p) => setF((x) => ({ ...x, ...p }))} errors={shown} passwordSet={Boolean(saved?.passwordSet)} />
        <div className="flex flex-col gap-3 border-t border-border pt-5">
          <div className="flex flex-wrap items-end gap-3">
            <FormField
              label={ta("mail.testTo")}
              hint={ta("mail.testHint")}
              error={testTouched && toProblem ? ta(toProblem) : undefined}
              className="min-w-64 flex-1 lg:max-w-md"
            >
              {(field) => <Input {...field} type="email" value={to} autoComplete="email" onChange={(e) => setTo(e.target.value)} />}
            </FormField>
            <Button
              type="button"
              variant="secondary"
              size="sm"
              className="mb-6"
              loading={busy === "test"}
              onClick={() => {
                setTouched(true);
                setTestTouched(true);
                if (invalid || toProblem) return;
                void act("test", async () => setResult(await setupApi.mailTest(token, to.trim(), mailPayload(f))));
              }}
            >
              {ta("mail.test")}
            </Button>
          </div>
          {result ? <MailTestOutcome result={result} /> : check && !result ? <CheckLine ok={check.ok}>{check.ok ? t("test.ok") : (check.detail ?? "–")}</CheckLine> : null}
        </div>
        {error ? <Callout variant="danger">{error}</Callout> : null}
      </CardContent>
      <StepFooter back={back}>
        <Button
          type="button"
          variant="ghost"
          loading={busy === "skip"}
          onClick={() =>
            void act("skip", async () => {
              await save({ step: 4, section: "mail", skip: true });
              next();
            })
          }
        >
          {t("skip")}
        </Button>
        <Button
          type="button"
          loading={busy === "next"}
          onClick={() => {
            setTouched(true);
            if (invalid) return;
            void act("next", async () => {
              await save({ step: 4, section: "mail", data: { mail: mailPayload(f) } });
              next();
            });
          }}
        >
          {tc("continue")}
        </Button>
      </StepFooter>
    </>
  );
}

/* ---------- 4: MAW ---------- */

export function MawStep({ token, draft, save, next, back }: StepProps) {
  const t = useTranslations("setup");
  const tc = useTranslations("common");
  const ta = useTranslations("system.config.app");
  const problem = useProblemMessage();
  const saved = draft?.data.maw ?? null;
  const [f, setF] = useState<MawForm>(() => mawFormFrom(saved));
  const [touched, setTouched] = useState(false);
  const [result, setResult] = useState<MawTestResult | null>(null);
  const [busy, setBusy] = useState<"test" | "next" | "skip" | null>(null);
  const [error, setError] = useState<string | null>(null);
  const errors = mawErrors(f);
  const invalid = Object.keys(errors).length > 0;
  const shown = touched ? Object.fromEntries(Object.entries(errors).map(([k, v]) => [k, ta(v)])) : {};
  const check = draft?.checks?.maw ?? null;

  const act = async (kind: "test" | "next" | "skip", fn: () => Promise<void>) => {
    setBusy(kind);
    setError(null);
    try {
      await fn();
    } catch (e) {
      setError(problem(e));
    } finally {
      setBusy(null);
    }
  };

  return (
    <>
      <CardContent className="flex flex-col gap-6">
        <Badge variant="outline" className="w-fit">
          {t("optional")}
        </Badge>
        <MawFields value={f} onChange={(p) => setF((x) => ({ ...x, ...p }))} errors={shown} apiKeySet={Boolean(saved?.apiKeySet)} />
        <div className="flex flex-col gap-2">
          <div>
            <Button
              type="button"
              variant="secondary"
              size="sm"
              loading={busy === "test"}
              onClick={() => {
                setTouched(true);
                if (invalid) return;
                void act("test", async () => setResult(await setupApi.mawTest(token, mawPayload(f))));
              }}
            >
              {ta("maw.test")}
            </Button>
          </div>
          <p className="text-xs text-muted">{ta("maw.testHint")}</p>
          {result ? <MawTestOutcome result={result} /> : check ? <CheckLine ok={check.ok}>{check.ok ? t("test.ok") : (check.detail ?? "–")}</CheckLine> : null}
        </div>
        {error ? <Callout variant="danger">{error}</Callout> : null}
      </CardContent>
      <StepFooter back={back}>
        <Button
          type="button"
          variant="ghost"
          loading={busy === "skip"}
          onClick={() =>
            void act("skip", async () => {
              await save({ step: 5, section: "maw", skip: true });
              next();
            })
          }
        >
          {t("skip")}
        </Button>
        <Button
          type="button"
          loading={busy === "next"}
          onClick={() => {
            setTouched(true);
            if (invalid) return;
            void act("next", async () => {
              await save({ step: 5, section: "maw", data: { maw: mawPayload(f) } });
              next();
            });
          }}
        >
          {tc("continue")}
        </Button>
      </StepFooter>
    </>
  );
}

/* ---------- 5: backup policy (+ optional offsite target) ---------- */

interface OffsiteForm {
  kind: "s3" | "sftp";
  endpoint: string;
  region: string;
  bucket: string;
  prefix: string;
  pathStyle: boolean;
  host: string;
  port: string;
  username: string;
  path: string;
  hostKey: string;
  retentionDays: string;
  accessKeyId: string;
  secretAccessKey: string;
  password: string;
  privateKey: string;
}

type OffsiteProblem = "required" | "httpsRequired" | "portInvalid" | "retentionInvalid" | "authRequired";

function offsiteFormFrom(o: SetupOffsiteDraft | null | undefined): OffsiteForm {
  return {
    kind: o?.kind ?? "s3",
    endpoint: o?.s3?.endpoint ?? "",
    region: o?.s3?.region ?? "",
    bucket: o?.s3?.bucket ?? "",
    prefix: o?.s3?.prefix ?? "",
    pathStyle: o?.s3?.pathStyle ?? false,
    host: o?.sftp?.host ?? "",
    port: String(o?.sftp?.port ?? 22),
    username: o?.sftp?.username ?? "",
    path: o?.sftp?.path ?? "",
    hostKey: o?.sftp?.hostKey ?? "",
    retentionDays: String(o?.retentionDays ?? 30),
    accessKeyId: "",
    secretAccessKey: "",
    password: "",
    privateKey: "",
  };
}

const intIn = (v: string, min: number, max: number) => /^\d+$/.test(v.trim()) && Number(v) >= min && Number(v) <= max;

function offsiteProblems(f: OffsiteForm, stored: SetupOffsiteDraft["secretsSet"]): Partial<Record<keyof OffsiteForm, OffsiteProblem>> {
  const p: Partial<Record<keyof OffsiteForm, OffsiteProblem>> = {};
  const empty = (v: string) => v.trim() === "";
  if (f.kind === "s3") {
    if (empty(f.endpoint)) p.endpoint = "required";
    else if (!/^https:\/\//i.test(f.endpoint.trim())) p.endpoint = "httpsRequired";
    if (empty(f.bucket)) p.bucket = "required";
    if (empty(f.accessKeyId) && !stored?.accessKeyId) p.accessKeyId = "required";
    if (empty(f.secretAccessKey) && !stored?.secretAccessKey) p.secretAccessKey = "required";
  } else {
    if (empty(f.host)) p.host = "required";
    if (!intIn(f.port, 1, 65535)) p.port = "portInvalid";
    if (empty(f.username)) p.username = "required";
    if (empty(f.path)) p.path = "required";
    if (empty(f.hostKey)) p.hostKey = "required";
    if (empty(f.password) && empty(f.privateKey) && !stored?.password && !stored?.privateKey) p.password = "authRequired";
  }
  if (!intIn(f.retentionDays, 1, 3650)) p.retentionDays = "retentionInvalid";
  return p;
}

function offsiteDraft(f: OffsiteForm): SetupOffsiteDraft {
  const secrets: NonNullable<SetupOffsiteDraft["secrets"]> = {};
  if (f.kind === "s3") {
    if (f.accessKeyId) secrets.accessKeyId = f.accessKeyId;
    if (f.secretAccessKey) secrets.secretAccessKey = f.secretAccessKey;
  } else {
    if (f.password) secrets.password = f.password;
    if (f.privateKey) secrets.privateKey = f.privateKey;
  }
  return {
    kind: f.kind,
    ...(f.kind === "s3"
      ? { s3: { endpoint: f.endpoint.trim(), region: f.region.trim(), bucket: f.bucket.trim(), prefix: f.prefix.trim(), pathStyle: f.pathStyle } }
      : { sftp: { host: f.host.trim(), port: Number(f.port), username: f.username.trim(), path: f.path.trim(), hostKey: f.hostKey.trim() } }),
    retentionDays: Number(f.retentionDays),
    ...(Object.keys(secrets).length > 0 ? { secrets } : {}),
  };
}

export function BackupStep({ token, draft, save, next, back }: StepProps) {
  const t = useTranslations("setup");
  const tc = useTranslations("common");
  const tf = useTranslations("system.config.fields");
  const tp = useTranslations("system.config.problems");
  const to = useTranslations("system.offsite");
  const problem = useProblemMessage();
  const ids = { enabled: useId(), pathStyle: useId() };
  const savedBackup = draft?.data.backup ?? null;
  const infraBackup = draft?.infra?.settings?.backup ?? null;
  const [time, setTime] = useState(savedBackup?.time ?? infraBackup?.time ?? "02:30");
  const [retention, setRetention] = useState(String(savedBackup?.retentionDays ?? infraBackup?.retentionDays ?? 35));
  const [enabled, setEnabled] = useState(Boolean(savedBackup?.offsite));
  const [o, setO] = useState<OffsiteForm>(() => offsiteFormFrom(savedBackup?.offsite));
  const [touched, setTouched] = useState(false);
  const [busy, setBusy] = useState<"test" | "next" | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [testJob, setTestJob] = useState<string | null>(null);
  const stored = draft?.data.backup?.offsite?.secretsSet ?? null;
  const polled = useSetupJob(testJob ? { token } : null, testJob);
  const testState = polled.data?.state ?? (testJob ? "QUEUED" : null);
  const testDone = testState !== null && TERMINAL_JOB_STATES.includes(testState);
  const check = draft?.checks?.offsite ?? null;

  const timeProblem = time.trim() === "" ? "required" : !isHhmm(time.trim()) ? "invalid" : null;
  const retentionProblem = !intIn(retention, RETENTION_MIN, RETENTION_MAX) ? "out_of_range" : null;
  const op = enabled ? offsiteProblems(o, stored) : {};
  const invalid = timeProblem !== null || retentionProblem !== null || Object.keys(op).length > 0;
  const oe = (k: keyof OffsiteForm) => (touched && op[k] ? to(op[k]) : undefined);
  const set = (p: Partial<OffsiteForm>) => setO((x) => ({ ...x, ...p }));

  const payload = () => ({
    backup: { time: time.trim(), retentionDays: Number(retention), offsite: enabled ? offsiteDraft(o) : null },
  });
  const clearSecrets = () => setO((x) => ({ ...x, accessKeyId: "", secretAccessKey: "", password: "", privateKey: "" }));

  const act = async (kind: "test" | "next", fn: () => Promise<void>) => {
    setBusy(kind);
    setError(null);
    try {
      await fn();
    } catch (e) {
      setError(problem(e));
    } finally {
      setBusy(null);
    }
  };

  const text = (k: keyof OffsiteForm, label: string, required = false, hint?: string) => (
    <FormField label={label} hint={hint} error={oe(k)} required={required}>
      {(field) => (
        <Input {...field} value={o[k] as string} autoComplete="off" spellCheck={false} onChange={(e) => set({ [k]: e.target.value } as Partial<OffsiteForm>)} />
      )}
    </FormField>
  );

  return (
    <>
      <CardContent className="flex flex-col gap-6">
        <div className="grid gap-5 sm:grid-cols-2 lg:max-w-2xl">
          <FormField
            label={tf("backupTime")}
            hint={tf("backupTimeHint")}
            error={touched && timeProblem ? tp(timeProblem) : undefined}
            required
          >
            {(field) => <Input {...field} type="time" step={60} value={time} onChange={(e) => setTime(e.target.value)} />}
          </FormField>
          <FormField label={tf("retentionDays")} hint={tf("retentionHint")} error={touched && retentionProblem ? tp(retentionProblem) : undefined} required>
            {(field) => (
              <Input
                {...field}
                type="number"
                inputMode="numeric"
                min={RETENTION_MIN}
                max={RETENTION_MAX}
                value={retention}
                onChange={(e) => setRetention(e.target.value)}
              />
            )}
          </FormField>
        </div>
        <p className="text-xs text-muted">{t("backup.appliedOnComplete")}</p>

        <FieldGroup legend={to("title")}>
          <div className="flex items-start gap-3">
            <Switch id={ids.enabled} checked={enabled} onCheckedChange={setEnabled} aria-describedby={`${ids.enabled}-hint`} />
            <div className="flex flex-col gap-0.5">
              <Label htmlFor={ids.enabled}>{t("backup.offsiteEnable")}</Label>
              <p id={`${ids.enabled}-hint`} className="text-xs text-muted">
                {t("backup.offsiteHint")}
              </p>
            </div>
          </div>
          {!enabled ? (
            <Callout variant="warning">{t("backup.offsiteSkipped")}</Callout>
          ) : (
            <div className="flex flex-col gap-5">
              <FormField label={to("kindLabel")} required className="lg:max-w-md">
                {(field) => (
                  <Select<"s3" | "sftp">
                    {...field}
                    value={o.kind}
                    onValueChange={(v) => set({ kind: v })}
                    options={[
                      { value: "s3", label: to("kind.s3") },
                      { value: "sftp", label: to("kind.sftp") },
                    ]}
                  />
                )}
              </FormField>
              {o.kind === "s3" ? (
                <div className="grid gap-5 lg:grid-cols-2">
                  {text("endpoint", to("s3Endpoint"), true, to("s3EndpointHint"))}
                  {text("region", to("s3Region"))}
                  {text("bucket", to("s3Bucket"), true)}
                  {text("prefix", to("s3Prefix"), false, to("s3PrefixHint"))}
                  <div className="flex items-center gap-2 lg:col-span-2">
                    <Checkbox id={ids.pathStyle} checked={o.pathStyle} onCheckedChange={(v) => set({ pathStyle: v === true })} />
                    <Label htmlFor={ids.pathStyle} className="font-normal">
                      {to("s3PathStyle")}
                    </Label>
                  </div>
                  <SecretField
                    label={to("s3AccessKeyId")}
                    value={o.accessKeyId}
                    stored={Boolean(stored?.accessKeyId)}
                    onChange={(v) => set({ accessKeyId: v })}
                  />
                  <SecretField
                    label={to("s3SecretAccessKey")}
                    value={o.secretAccessKey}
                    stored={Boolean(stored?.secretAccessKey)}
                    onChange={(v) => set({ secretAccessKey: v })}
                  />
                  {touched && (op.accessKeyId || op.secretAccessKey) ? (
                    <p className="text-xs font-medium text-danger lg:col-span-2">{to("required")}</p>
                  ) : null}
                </div>
              ) : (
                <div className="grid gap-5 lg:grid-cols-2">
                  {text("host", to("sftpHost"), true)}
                  {text("port", to("sftpPort"), true)}
                  {text("username", to("sftpUsername"), true)}
                  {text("path", to("sftpPath"), true)}
                  <FormField label={to("sftpHostKey")} hint={to("sftpHostKeyHint")} error={oe("hostKey")} required className="lg:col-span-2">
                    {(field) => (
                      <Textarea
                        {...field}
                        rows={2}
                        value={o.hostKey}
                        spellCheck={false}
                        className="font-mono text-xs"
                        onChange={(e) => set({ hostKey: e.target.value })}
                      />
                    )}
                  </FormField>
                  <SecretField label={to("sftpPassword")} value={o.password} stored={Boolean(stored?.password)} onChange={(v) => set({ password: v })} />
                  <FormField
                    label={to("sftpPrivateKey")}
                    hint={stored?.privateKey ? to("secretStored") : to("secretNotStored")}
                  >
                    {(field) => (
                      <Textarea
                        {...field}
                        rows={3}
                        value={o.privateKey}
                        spellCheck={false}
                        autoComplete="off"
                        className="font-mono text-xs"
                        onChange={(e) => set({ privateKey: e.target.value })}
                      />
                    )}
                  </FormField>
                  <p className={touched && op.password ? "text-xs font-medium text-danger lg:col-span-2" : "text-xs text-muted lg:col-span-2"}>
                    {touched && op.password ? to("authRequired") : to("sftpAuthHint")}
                  </p>
                </div>
              )}
              <FormField label={to("retentionDays")} hint={to("retentionHint")} error={oe("retentionDays")} required className="lg:max-w-xs">
                {(field) => (
                  <Input
                    {...field}
                    type="number"
                    inputMode="numeric"
                    min={1}
                    max={3650}
                    value={o.retentionDays}
                    onChange={(e) => set({ retentionDays: e.target.value })}
                  />
                )}
              </FormField>
              <div className="flex flex-col gap-2">
                <div>
                  <Button
                    type="button"
                    variant="secondary"
                    size="sm"
                    loading={busy === "test" || (testJob !== null && !testDone)}
                    onClick={() => {
                      setTouched(true);
                      if (invalid) return;
                      void act("test", async () => {
                        await save({ step: 5, section: "backup", data: payload() });
                        clearSecrets();
                        setTestJob((await setupApi.offsiteTest(token)).jobId);
                      });
                    }}
                  >
                    {t("backup.offsiteTest")}
                  </Button>
                </div>
                {testJob && !testDone ? (
                  <p role="status" className="text-sm text-muted">
                    {t("test.running")}
                  </p>
                ) : null}
                {testDone ? (
                  testState === "SUCCEEDED" ? (
                    <CheckLine ok>{t("backup.offsiteOk")}</CheckLine>
                  ) : (
                    <ErrorExplanation error={polled.data?.errorCode ?? "offsite_failed"} detail={polled.data?.errorDetail}>
                      <p className="mt-2 text-sm">{t("backup.offsiteFailed")}</p>
                    </ErrorExplanation>
                  )
                ) : !testJob && check ? (
                  <CheckLine ok={check.ok}>{check.ok ? t("backup.offsiteOk") : t("backup.offsiteFailed")}</CheckLine>
                ) : null}
                <p className="text-xs text-muted">{to("secretsNote")}</p>
              </div>
            </div>
          )}
        </FieldGroup>
        {error ? <Callout variant="danger">{error}</Callout> : null}
      </CardContent>
      <StepFooter back={back}>
        <Button
          type="button"
          loading={busy === "next"}
          onClick={() => {
            setTouched(true);
            if (invalid) return;
            void act("next", async () => {
              await save({ step: 6, section: "backup", data: payload() });
              if (!enabled) await save({ step: 6, section: "offsite", skip: true });
              clearSecrets();
              next();
            });
          }}
        >
          {tc("continue")}
        </Button>
      </StepFooter>
    </>
  );
}
