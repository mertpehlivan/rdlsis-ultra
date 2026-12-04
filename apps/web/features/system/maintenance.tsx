"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Eye, ShieldCheck, Wrench } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Skeleton } from "@/components/ui/skeleton";
import { opsApi } from "@/lib/api/endpoints";
import type { OpsJob } from "@/lib/api/system-types";
import { useInstant } from "@/lib/use-format";
import { ActionError } from "./lock";
import { ActionDialog, AgentNotice, ErrorExplanation, JobStartedNotice, OPS_KEY } from "./shared";

const MESSAGE_MAX = 500;

/** Maintenance mode (kurulum-yonetimi §5.5): visitors get a 503 page, the panel stays reachable. */
export function SystemMaintenance() {
  const t = useTranslations("system.maintenance");
  const instant = useInstant();
  const qc = useQueryClient();
  const messageId = useId();
  const [open, setOpen] = useState(false);
  const [message, setMessage] = useState("");
  const [started, setStarted] = useState<OpsJob | null>(null);
  const status = useQuery({ queryKey: [...OPS_KEY, "status"], queryFn: opsApi.status, refetchInterval: 15_000 });

  if (status.isPending) return <Skeleton className="h-64" />;
  if (status.isError) return <ErrorExplanation error={status.error} />;

  const s = status.data;
  const m = s.agent?.maintenance ?? null;
  const on = m?.enabled === true;
  const tooLong = message.trim().length > MESSAGE_MAX;

  return (
    <div className="flex flex-col gap-6">
      <AgentNotice data={s} />
      {started ? <JobStartedNotice job={started} onDismiss={() => setStarted(null)} /> : null}

      <Card>
        <CardHeader>
          <CardTitle className="flex flex-wrap items-center gap-2">
            <Wrench className="size-5 text-accent" aria-hidden="true" />
            {t("title")}
            {m !== null ? <Badge variant={on ? "warning" : "success"}>{on ? t("stateOn") : t("stateOff")}</Badge> : null}
          </CardTitle>
        </CardHeader>
        <CardContent className="flex flex-col gap-4 text-sm">
          {m === null ? <p className="text-muted">{t("stateUnknown")}</p> : null}
          {on && m?.since ? <p className="text-muted">{t("since", { time: instant(m.since) })}</p> : null}
          {on && m?.message ? (
            <div>
              <p className="font-medium">{t("currentMessage")}</p>
              <p className="mt-1 rounded-md border border-border bg-surface-2 px-3 py-2 whitespace-pre-wrap">{m.message}</p>
            </div>
          ) : null}
          {s.agentConfigured && s.agentReachable && m !== null ? (
            <div className="flex flex-col gap-3">
              {!on ? (
                <div className="flex flex-col gap-1.5">
                  <Label htmlFor={messageId}>{t("messageLabel")}</Label>
                  <Textarea
                    id={messageId}
                    value={message}
                    onChange={(e) => setMessage(e.target.value)}
                    rows={3}
                    aria-invalid={tooLong || undefined}
                    aria-describedby={`${messageId}-hint ${messageId}-count`}
                  />
                  <div className="flex flex-wrap justify-between gap-2 text-xs text-muted">
                    <p id={`${messageId}-hint`}>{t("messageHint")}</p>
                    <p id={`${messageId}-count`} className={tooLong ? "font-medium text-danger" : "tabular-nums"}>
                      {tooLong ? t("messageTooLong") : t("messageCount", { count: message.trim().length })}
                    </p>
                  </div>
                </div>
              ) : null}
              <div>
                <Button variant={on ? "primary" : "danger"} disabled={tooLong} onClick={() => setOpen(true)}>
                  {on ? t("turnOff") : t("turnOn")}
                </Button>
              </div>
            </div>
          ) : null}
        </CardContent>
      </Card>

      <Card>
        <CardHeader>
          <CardTitle>{t("explainTitle")}</CardTitle>
        </CardHeader>
        <CardContent>
          <ul className="flex flex-col gap-3 text-sm">
            <li className="flex gap-3">
              <Eye className="mt-0.5 size-4 shrink-0 text-muted" aria-hidden="true" />
              {t("explainVisitors")}
            </li>
            <li className="flex gap-3">
              <ShieldCheck className="mt-0.5 size-4 shrink-0 text-success" aria-hidden="true" />
              {t("explainAdmins")}
            </li>
            <li className="flex gap-3">
              <Wrench className="mt-0.5 size-4 shrink-0 text-muted" aria-hidden="true" />
              {t("explainData")}
            </li>
          </ul>
        </CardContent>
      </Card>

      <ActionDialog
        open={open}
        onOpenChange={setOpen}
        title={on ? t("offTitle") : t("onTitle")}
        description={on ? t("offDescription") : t("onDescription")}
        reason="required"
        destructive={!on}
        confirmLabel={on ? t("turnOff") : t("turnOn")}
        renderError={(e) => <ActionError error={e} />}
        onConfirm={async (reason) => {
          const job = await opsApi.maintenance(!on, reason ?? "", on ? null : message.trim() || null);
          setStarted(job);
          setMessage("");
          await qc.invalidateQueries({ queryKey: OPS_KEY });
        }}
      />
    </div>
  );
}
