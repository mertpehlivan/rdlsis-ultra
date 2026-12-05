"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CheckCircle2, CircleAlert, Download, FileArchive, Scale } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Skeleton } from "@/components/ui/skeleton";
import { Switch } from "@/components/ui/switch";
import { Link } from "@/i18n/navigation";
import { opsApi } from "@/lib/api/endpoints";
import { TERMINAL_JOB_STATES, type OpsJob, type OpsPolicy } from "@/lib/api/system-types";
import { saveDownloadedFile } from "@/lib/download";
import { useInstant } from "@/lib/use-format";
import { ActionError } from "./lock";
import {
  ActionDialog,
  AgentNotice,
  ErrorExplanation,
  JobStateBadge,
  OPS_KEY,
  ReasonField,
  reasonProblem,
  useBytes,
  useOperationLabel,
} from "./shared";

/** Diagnostics (kurulum-yonetimi §5.6, K30): bundle and operations policy; the K28 heartbeat has its own page (O8). */
export function SystemDiagnostics() {
  return (
    <div className="flex flex-col gap-6">
      <BundleCard />
      <FleetPointer />
      <PolicyCard />
    </div>
  );
}

export async function sha256Hex(blob: Blob): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", await blob.arrayBuffer());
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function BundleCard() {
  const t = useTranslations("system.diagnostics");
  const tc = useTranslations("system.common");
  const instant = useInstant();
  const bytes = useBytes();
  const op = useOperationLabel();
  const qc = useQueryClient();
  const linesId = useId();
  const [logLines, setLogLines] = useState("500");
  const [reason, setReason] = useState("");
  const [touched, setTouched] = useState(false);
  const [check, setCheck] = useState<{ id: string; ok: boolean } | null>(null);
  const [downloadError, setDownloadError] = useState<unknown>(null);

  const recent = useQuery({
    queryKey: [...OPS_KEY, "jobs", { type: "diag.bundle" }],
    queryFn: () => opsApi.jobs({ type: "diag.bundle", page: 0, size: 5 }),
    refetchInterval: (q) => (q.state.data?.items.some((j) => !TERMINAL_JOB_STATES.includes(j.state)) ? 3000 : false),
  });
  const n = Number(logLines);
  const linesOk = /^\d+$/.test(logLines.trim()) && n >= 1 && n <= 5000;
  const create = useMutation({
    mutationFn: () => opsApi.diagBundle(reason.trim() || null, n),
    onSuccess: async () => {
      setReason("");
      setTouched(false);
      await qc.invalidateQueries({ queryKey: [...OPS_KEY, "jobs"] });
    },
  });
  const download = useMutation({
    mutationFn: async (job: OpsJob) => {
      setDownloadError(null);
      const res = await opsApi.artifact(job.id);
      if (res.kind !== "file") return;
      const expected = res.headers.get("X-Artifact-Sha256") ?? job.artifact?.sha256 ?? null;
      const actual = await sha256Hex(res.file.blob);
      setCheck({ id: job.id, ok: !expected || expected === actual });
      saveDownloadedFile(res.file, job.artifact?.name ?? `rdlultra-${job.agentJobId ?? job.id}.zip`);
    },
    onError: setDownloadError,
  });

  const submit = () => {
    setTouched(true);
    if (!linesOk || reasonProblem(reason, "optional")) return;
    create.mutate();
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <FileArchive className="size-5 text-accent" aria-hidden="true" />
          {t("bundleTitle")}
        </CardTitle>
        <CardDescription>{t("bundleDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-5">
        <AgentNotice data={recent.data} />
        {recent.data?.agentConfigured === false ? null : (
          <form
            className="flex flex-col gap-4"
            onSubmit={(e) => {
              e.preventDefault();
              submit();
            }}
          >
            <div className="flex max-w-xs flex-col gap-1.5">
              <Label htmlFor={linesId}>{t("logLines")}</Label>
              <Input
                id={linesId}
                inputMode="numeric"
                value={logLines}
                onChange={(e) => setLogLines(e.target.value)}
                aria-invalid={touched && !linesOk ? true : undefined}
                aria-describedby={`${linesId}-hint`}
              />
              <p id={`${linesId}-hint`} className={touched && !linesOk ? "text-xs font-medium text-danger" : "text-xs text-muted"}>
                {touched && !linesOk ? t("logLinesInvalid") : t("logLinesHint")}
              </p>
            </div>
            <ReasonField value={reason} onChange={setReason} mode="optional" showError={touched} />
            {create.isError ? <ActionError error={create.error} /> : null}
            <div>
              <Button type="submit" loading={create.isPending}>
                {t("create")}
              </Button>
            </div>
          </form>
        )}

        <section aria-labelledby="diag-recent" className="flex flex-col gap-3">
          <h3 id="diag-recent" className="font-semibold">
            {t("recent")}
          </h3>
          {recent.isPending ? (
            <Skeleton className="h-20" />
          ) : recent.isError ? (
            <ErrorExplanation error={recent.error} />
          ) : recent.data.items.length === 0 ? (
            <p className="text-sm text-muted">{t("recentEmpty")}</p>
          ) : (
            <ul className="flex flex-col divide-y divide-border rounded-md border border-border">
              {recent.data.items.map((j) => (
                <li key={j.id} className="flex flex-col gap-2 p-3 text-sm">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="font-medium">{instant(j.requestedAt)}</span>
                      <JobStateBadge state={j.state} />
                      {!TERMINAL_JOB_STATES.includes(j.state) ? <span className="text-muted">{t("preparing")}</span> : null}
                    </div>
                    <div className="flex flex-wrap gap-2">
                      <Button asChild size="sm" variant="ghost">
                        <Link href={`/panel/admin/system/jobs/${j.id}`} aria-label={`${tc("viewJob")}: ${op(j.type)}`}>
                          {tc("viewJob")}
                        </Link>
                      </Button>
                      {j.state === "SUCCEEDED" && j.artifact ? (
                        <Button
                          size="sm"
                          variant="secondary"
                          aria-label={t("downloadLabel", { time: instant(j.requestedAt) })}
                          loading={download.isPending && download.variables?.id === j.id}
                          onClick={() => download.mutate(j)}
                        >
                          <Download aria-hidden="true" />
                          {t("download")}
                        </Button>
                      ) : null}
                    </div>
                  </div>
                  {j.artifact ? (
                    <dl className="grid gap-x-4 gap-y-1 text-xs sm:grid-cols-[auto_1fr]">
                      {j.artifact.name ? (
                        <>
                          <dt className="text-muted">{t("colFile")}</dt>
                          <dd className="font-mono break-all">{j.artifact.name}</dd>
                        </>
                      ) : null}
                      <dt className="text-muted">{t("size")}</dt>
                      <dd>
                        {bytes(j.artifact.size)}
                        {typeof j.result?.entries === "number" ? ` · ${t("entries", { count: j.result.entries })}` : null}
                      </dd>
                      <dt className="text-muted">{t("sha256")}</dt>
                      <dd className="font-mono break-all">{j.artifact.sha256 ?? "–"}</dd>
                    </dl>
                  ) : null}
                  {check?.id === j.id ? (
                    <p className={check.ok ? "flex items-center gap-1.5 text-success" : "flex items-center gap-1.5 text-danger"} role="status">
                      {check.ok ? <CheckCircle2 className="size-4" aria-hidden="true" /> : <CircleAlert className="size-4" aria-hidden="true" />}
                      {check.ok ? t("verified") : t("mismatch")}
                    </p>
                  ) : null}
                  {j.errorCode ? <ErrorExplanation error={j.errorCode} detail={j.errorDetail} /> : null}
                </li>
              ))}
            </ul>
          )}
          {downloadError ? <ErrorExplanation error={downloadError} /> : null}
        </section>
      </CardContent>
    </Card>
  );
}

/** The heartbeat moved to its own page (O8): a pointer, so operators used to finding it here still do. */
function FleetPointer() {
  const t = useTranslations("system.diagnostics");
  return (
    <Callout variant="info" title={t("fleetMovedTitle")}>
      <p>{t("fleetMovedBody")}</p>
      <p className="mt-2">
        <Link href="/panel/admin/system/fleet" className="font-medium text-accent underline-offset-4 hover:underline">
          {t("fleetMovedLink")}
        </Link>
      </p>
    </Callout>
  );
}

type PolicyChange = { field: "fourEyes"; value: boolean };

function PolicyCard() {
  const t = useTranslations("system.diagnostics");
  const instant = useInstant();
  const qc = useQueryClient();
  const ids = { fourEyes: useId() };
  const [change, setChange] = useState<PolicyChange | null>(null);
  const [saved, setSaved] = useState(false);
  const policy = useQuery({ queryKey: [...OPS_KEY, "policy"], queryFn: opsApi.policy });

  const dialog = (c: PolicyChange | null) => {
    if (!c) return { title: "", body: "" };
    return c.value ? { title: t("fourEyesOnTitle"), body: t("fourEyesOnBody") } : { title: t("fourEyesOffTitle"), body: "" };
  };
  const d = dialog(change);
  const fourEyesOff = change?.field === "fourEyes" && !change.value;

  const row = (p: OpsPolicy, field: PolicyChange["field"], id: string, label: string, hint: string) => (
    <div className="flex items-start justify-between gap-4">
      <div className="flex flex-col gap-0.5">
        <Label htmlFor={id}>{label}</Label>
        <p id={`${id}-hint`} className="text-xs text-muted">
          {hint}
        </p>
      </div>
      <Switch
        id={id}
        checked={p[field]}
        aria-describedby={`${id}-hint`}
        onCheckedChange={(v) => {
          setSaved(false);
          setChange({ field, value: v });
        }}
      />
    </div>
  );

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Scale className="size-5 text-accent" aria-hidden="true" />
          {t("policyTitle")}
        </CardTitle>
        <CardDescription>{t("policyDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-5 text-sm">
        {policy.isPending ? (
          <Skeleton className="h-24" />
        ) : policy.isError ? (
          <ErrorExplanation error={policy.error} />
        ) : (
          <>
            {row(policy.data, "fourEyes", ids.fourEyes, t("fourEyes"), t("fourEyesHint"))}
            <p className="text-muted">
              {t("operators", { count: policy.data.operators })}
              {policy.data.updatedAt ? ` ${t("policyUpdated", { time: instant(policy.data.updatedAt) })}` : null}
            </p>
            {policy.data.fourEyes && policy.data.operators < 2 ? <Callout variant="warning">{t("singleOperator")}</Callout> : null}
            {saved ? (
              <Callout variant="success" role="status">
                {t("saved")}
              </Callout>
            ) : null}
          </>
        )}
      </CardContent>
      <ActionDialog
        open={change !== null}
        onOpenChange={(o) => {
          if (!o) setChange(null);
        }}
        title={d.title}
        description={d.body || undefined}
        reason="required"
        destructive={fourEyesOff}
        confirmLabel={change?.value ? t("turnOn") : t("turnOff")}
        onConfirm={async (reason) => {
          if (!change) return;
          await opsApi.updatePolicy({ [change.field]: change.value, reason: reason ?? "" });
          setSaved(true);
          await qc.invalidateQueries({ queryKey: OPS_KEY });
        }}
      >
        {fourEyesOff ? (
          <Callout variant="danger">
            {t("fourEyesOffWarning")}
          </Callout>
        ) : null}
      </ActionDialog>
    </Card>
  );
}
