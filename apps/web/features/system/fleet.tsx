"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { CheckCircle2, History, Radio, Send, ShieldCheck } from "lucide-react";
import { useTranslations } from "next-intl";
import { useCallback, useId, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Label } from "@/components/ui/label";
import { Skeleton } from "@/components/ui/skeleton";
import { Switch } from "@/components/ui/switch";
import { Link } from "@/i18n/navigation";
import { opsApi } from "@/lib/api/endpoints";
import type { FleetHeartbeat, HeartbeatSettingResult } from "@/lib/api/system-types";
import {
  HEARTBEAT_FIELDS,
  fieldSection,
  isKnownAgentState,
  isKnownFleetError,
  jsonLiteral,
  resultTone,
  valueAt,
} from "@/lib/heartbeat-fields";
import { useInstant } from "@/lib/use-format";
import { ActionDialog, AgentNotice, ErrorExplanation, JobStateBadge, OPS_KEY, useDuration } from "./shared";

const HEARTBEAT_KEY = [...OPS_KEY, "heartbeat"] as const;

/** Filo bildirimi (O8, K28): the institution's decision, the agent's sending state, the exact payload, the last send. */
export function SystemFleet() {
  const hb = useQuery({
    queryKey: HEARTBEAT_KEY,
    queryFn: opsApi.heartbeat,
    // while a settings version that changes the decision is applied, follow its job
    refetchInterval: (query) => (query.state.data?.pending ? 3_000 : 60_000),
  });
  if (hb.isPending) {
    return (
      <div className="flex flex-col gap-6">
        <Skeleton className="h-48" />
        <Skeleton className="h-72" />
      </div>
    );
  }
  if (hb.isError) return <ErrorExplanation error={hb.error} />;
  return (
    <div className="flex flex-col gap-6">
      <AgentNotice data={hb.data} />
      <StatusCard data={hb.data} />
      <PayloadCard data={hb.data} />
      <LastSendCard data={hb.data} />
    </div>
  );
}

/** Localised description of a send result code (unknown codes keep the code). */
function useFleetError(): (code: string) => string {
  const t = useTranslations("system.fleet.errors");
  return useCallback((code) => (isKnownFleetError(code) ? t(code) : code), [t]);
}

/* ---------- status and setting ---------- */

function StatusCard({ data }: { data: FleetHeartbeat }) {
  const t = useTranslations("system.fleet");
  const instant = useInstant();
  const duration = useDuration();
  const qc = useQueryClient();
  const switchId = useId();
  const [target, setTarget] = useState<boolean | null>(null);
  const [result, setResult] = useState<HeartbeatSettingResult | null>(null);
  const agent = data.agent;
  const pending = data.pending;

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Radio className="size-5 text-accent" aria-hidden="true" />
          {t("statusTitle")}
        </CardTitle>
        <CardDescription>{t("statusDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-5 text-sm">
        <div className="flex items-start justify-between gap-4">
          <div className="flex flex-col gap-0.5">
            <Label htmlFor={switchId}>{t("setting")}</Label>
            <p id={`${switchId}-hint`} className="text-xs text-muted">
              {t("settingHint")}
            </p>
          </div>
          <Switch
            id={switchId}
            checked={data.enabled ?? false}
            disabled={!data.agentConfigured || pending !== null}
            aria-describedby={`${switchId}-hint`}
            onCheckedChange={(v) => {
              setResult(null);
              setTarget(v);
            }}
          />
        </div>

        {data.enabled === null ? <Callout variant="info">{t("carriedOver")}</Callout> : null}

        {pending ? (
          <Callout
            variant="info"
            title={t("pendingTitle", { version: pending.version })}
            action={
              pending.job ? (
                <Link href={`/panel/admin/system/jobs/${pending.job.id}`} className="font-medium text-accent underline-offset-4 hover:underline">
                  {t("viewJob")}
                </Link>
              ) : undefined
            }
          >
            <p>{pending.enabled === false ? t("pendingOff") : t("pendingOn")}</p>
            {pending.job ? (
              <p className="mt-1 flex items-center gap-2">
                <span className="text-muted">{t("jobState")}</span>
                <JobStateBadge state={pending.job.state} />
              </p>
            ) : null}
          </Callout>
        ) : null}

        {result ? (
          result.unchanged ? (
            <Callout variant="info" role="status">
              {t("unchanged")}
            </Callout>
          ) : (
            <Callout variant="success" role="status">
              {t("savedBody", { version: result.version ?? 0 })}{" "}
              <Link href="/panel/admin/system/config" className="font-medium text-accent underline-offset-4 hover:underline">
                {t("configHistory")}
              </Link>
            </Callout>
          )
        ) : null}

        {agent ? (
          <dl className="grid gap-x-4 gap-y-2 sm:grid-cols-[minmax(10rem,auto)_1fr]">
            <dt className="text-muted">{t("agentStateLabel")}</dt>
            <dd className="flex flex-col gap-1">
              <AgentStateBadge state={agent.state} />
              {isKnownAgentState(agent.state) ? <span className="text-xs text-muted">{t(`agentState.${agent.state}.help`)}</span> : null}
            </dd>
            <dt className="text-muted">{t("endpoint")}</dt>
            <dd className="flex flex-col gap-1">
              <span className="font-mono text-xs break-all">{agent.endpoint}</span>
              <span className="text-xs text-muted">{t("endpointHint")}</span>
            </dd>
            <dt className="text-muted">{t("interval")}</dt>
            <dd>{duration(agent.intervalSeconds)}</dd>
            <dt className="text-muted">{t("nextAttempt")}</dt>
            <dd>{agent.enabled && agent.nextAttemptAt ? instant(agent.nextAttemptAt) : "–"}</dd>
            <dt className="text-muted">{t("lastSuccess")}</dt>
            <dd>{data.lastSuccessAt ? instant(data.lastSuccessAt) : t("never")}</dd>
            {data.settingsVersion !== null ? (
              <>
                <dt className="text-muted">{t("settingsVersion")}</dt>
                <dd>
                  <Link href="/panel/admin/system/config" className="underline underline-offset-2">
                    {t("settingsVersionValue", { version: data.settingsVersion })}
                  </Link>
                </dd>
              </>
            ) : null}
          </dl>
        ) : data.agentConfigured ? (
          <p className="text-muted">{t("noAgentAnswer")}</p>
        ) : null}

        <p className="flex items-start gap-2 text-xs text-muted">
          <ShieldCheck className="mt-0.5 size-4 shrink-0" aria-hidden="true" />
          {t("viewOnly")}
        </p>
      </CardContent>

      <ActionDialog
        open={target !== null}
        onOpenChange={(o) => {
          if (!o) setTarget(null);
        }}
        title={target ? t("onTitle") : t("offTitle")}
        description={target ? t("onBody") : t("offBody")}
        reason="required"
        confirmLabel={target ? t("turnOn") : t("turnOff")}
        onConfirm={async (reason) => {
          if (target === null) return;
          const r = await opsApi.setHeartbeat({ enabled: target, reason: reason ?? "" });
          setResult(r);
          await qc.invalidateQueries({ queryKey: OPS_KEY });
        }}
      >
        <Callout variant="info">{t("appliedAsSettings")}</Callout>
      </ActionDialog>
    </Card>
  );
}

function AgentStateBadge({ state }: { state: string }) {
  const t = useTranslations("system.fleet.agentState");
  const variant = state === "enabled" ? "success" : state === "awaiting_settings" ? "warning" : "neutral";
  return <Badge variant={variant}>{isKnownAgentState(state) ? t(`${state}.label`) : state}</Badge>;
}

/* ---------- "şu bilgiler gönderiliyor" ---------- */

function PayloadCard({ data }: { data: FleetHeartbeat }) {
  const t = useTranslations("system.fleet");
  const preId = useId();
  const sending = data.enabled === true && data.agent?.enabled === true;
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <Send className="size-5 text-accent" aria-hidden="true" />
          {t("payloadTitle")}
        </CardTitle>
        <CardDescription>{t("payloadDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4 text-sm">
        {data.payloadText === null ? (
          <p className="text-muted">{data.agentConfigured ? t("noPreview") : t("noAgent")}</p>
        ) : (
          <>
            {!sending ? <Callout variant="info">{t("nothingSent")}</Callout> : null}
            {data.schemaValid === false ? (
              <Callout variant="danger" title={t("schemaInvalid")}>
                <ul className="list-disc ps-5 font-mono text-xs">
                  {data.violations.map((v) => (
                    <li key={v}>{v}</li>
                  ))}
                </ul>
              </Callout>
            ) : data.schemaValid ? (
              <p className="flex items-center gap-1.5 font-medium text-success">
                <CheckCircle2 className="size-4" aria-hidden="true" />
                {t("schemaValid", { schema: data.schema })}
              </p>
            ) : null}
            <div className="flex flex-col gap-1.5">
              <p id={preId} className="font-medium">
                {t("exactTitle")}
              </p>
              <p className="text-xs text-muted">{t("exactHint")}</p>
              <ExactPayload text={data.payloadText} labelledBy={preId} sha256={data.sha256} />
            </div>
            {data.payload ? <FieldsTable payload={data.payload} /> : null}
          </>
        )}
      </CardContent>
    </Card>
  );
}

/** The payload text exactly as the agent builds it (wrapped for reading; the characters are not changed). */
function ExactPayload({ text, sha256, labelledBy }: { text: string; sha256: string | null; labelledBy: string }) {
  const t = useTranslations("system.fleet");
  return (
    <>
      <pre
        tabIndex={0}
        aria-labelledby={labelledBy}
        className="max-h-80 overflow-auto rounded-md border border-border bg-surface-2 p-3 font-mono text-xs whitespace-pre-wrap break-all"
      >
        {text}
      </pre>
      {sha256 ? (
        <p className="text-xs text-muted">
          {t("sha256")} <span className="font-mono break-all text-fg">{sha256}</span>
        </p>
      ) : null}
    </>
  );
}

function FieldsTable({ payload }: { payload: unknown }) {
  const t = useTranslations("system.fleet");
  const sections = [...new Set(HEARTBEAT_FIELDS.map(fieldSection))];
  return (
    <div className="flex flex-col gap-2">
      <p className="font-medium">{t("fieldsTitle")}</p>
      <p className="text-xs text-muted">{t("fieldsHint")}</p>
      <div className="overflow-x-auto">
        <table className="w-full min-w-[40rem] text-sm">
          <caption className="sr-only">{t("fieldsTitle")}</caption>
          <thead>
            <tr className="border-b border-border text-xs text-muted">
              <th scope="col" className="py-1.5 pe-3 text-start font-medium">
                {t("colField")}
              </th>
              <th scope="col" className="py-1.5 pe-3 text-start font-medium">
                {t("colMeaning")}
              </th>
              <th scope="col" className="py-1.5 text-start font-medium">
                {t("colValue")}
              </th>
            </tr>
          </thead>
          {sections.map((section) => (
            <tbody key={section}>
              <tr>
                <th scope="colgroup" colSpan={3} className="pt-3 pb-1 text-start text-xs font-semibold tracking-wide text-muted uppercase">
                  {t(`sections.${section}` as "sections.envelope")}
                </th>
              </tr>
              {HEARTBEAT_FIELDS.filter((f) => fieldSection(f) === section).map((f) => (
                <tr key={f} className="border-b border-border align-top last:border-0">
                  <th scope="row" className="py-1.5 pe-3 text-start font-medium">
                    {t(`fields.${f}.label`)}
                    <span className="block font-mono text-xs font-normal text-muted">{f}</span>
                  </th>
                  <td className="py-1.5 pe-3 text-muted">{t(`fields.${f}.help`)}</td>
                  <td className="py-1.5 font-mono text-xs break-all">{jsonLiteral(valueAt(payload, f))}</td>
                </tr>
              ))}
            </tbody>
          ))}
        </table>
      </div>
    </div>
  );
}

/* ---------- last send ---------- */

function LastSendCard({ data }: { data: FleetHeartbeat }) {
  const t = useTranslations("system.fleet");
  const tr = useTranslations("system.fleet.result");
  const instant = useInstant();
  const fleetError = useFleetError();
  const preId = useId();
  const last = data.last;
  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <History className="size-5 text-accent" aria-hidden="true" />
          {t("lastTitle")}
        </CardTitle>
        <CardDescription>{t("lastDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4 text-sm">
        {!last ? (
          <p className="text-muted">{t("notSentYet")}</p>
        ) : (
          <>
            <dl className="grid gap-x-4 gap-y-2 sm:grid-cols-[minmax(10rem,auto)_1fr]">
              <dt className="text-muted">{t("lastAt")}</dt>
              <dd>{instant(last.at)}</dd>
              <dt className="text-muted">{t("lastResult")}</dt>
              <dd>
                <Badge variant={resultTone(last.result)}>
                  {last.result === "accepted" || last.result === "rejected" || last.result === "failed" || last.result === "refused"
                    ? tr(last.result)
                    : last.result}
                </Badge>
              </dd>
              {last.httpStatus !== null ? (
                <>
                  <dt className="text-muted">{t("httpStatus")}</dt>
                  <dd className="font-mono text-xs">{last.httpStatus}</dd>
                </>
              ) : null}
              {last.errorCode ? (
                <>
                  <dt className="text-muted">{t("lastError")}</dt>
                  <dd className="flex flex-col gap-0.5">
                    <span>{fleetError(last.errorCode)}</span>
                    <span className="font-mono text-xs text-muted">{last.errorCode}</span>
                  </dd>
                </>
              ) : null}
            </dl>
            {last.payloadText ? (
              <details className="rounded-md border border-border p-3">
                <summary className="cursor-pointer font-medium">{t("lastPayload")}</summary>
                <p id={preId} className="mt-2 text-xs text-muted">
                  {t("lastPayloadHint")}
                </p>
                <div className="mt-2 flex flex-col gap-1.5">
                  <ExactPayload text={last.payloadText} sha256={last.sha256} labelledBy={preId} />
                </div>
              </details>
            ) : last.result === "refused" ? (
              <p className="text-muted">{t("refusedNothingSent")}</p>
            ) : null}
          </>
        )}
      </CardContent>
    </Card>
  );
}
