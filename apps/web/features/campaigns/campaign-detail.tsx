"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Ban, CalendarClock, ChevronLeft, ChevronRight, FlaskConical, Send } from "lucide-react";
import { useLocale, useNow, useTranslations } from "next-intl";
import { useCallback, useId, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { toast } from "@/components/ui/toast";
import { useUnitNames } from "@/features/org/units";
import { useRefLabel } from "@/features/reference/ref-options";
import { campaignsApi } from "@/lib/api/endpoints";
import { CAMPAIGN_METRICS, RECIPIENT_STATUSES, type Campaign, type CampaignMetric, type RecipientStatus } from "@/lib/api/ops-types";
import type { LocaleCode, Uuid } from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage } from "@/lib/use-messages";
import { cn } from "@/lib/utils";
import { CampaignForm } from "./campaign-editor";
import { CAMPAIGNS_KEY, CampaignStatusBadge } from "./campaign-shared";

export interface CampaignDetailProps {
  campaignId: Uuid;
  requiredLocales: readonly LocaleCode[];
  ownEmail: string;
}

/** One campaign: draft editing, test send to self, schedule / cancel, delivery metrics and recipients. */
export function CampaignDetail({ campaignId, requiredLocales, ownEmail }: CampaignDetailProps) {
  const t = useTranslations("campaigns.detail");
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const key = [...CAMPAIGNS_KEY, "detail", campaignId] as const;
  const campaign = useQuery({
    queryKey: key,
    queryFn: () => campaignsApi.get(campaignId),
    refetchInterval: (q) => (q.state.data?.status === "SENDING" || q.state.data?.status === "SCHEDULED" ? 15_000 : false),
  });
  const [dirty, setDirty] = useState(false);
  const onDirtyChange = useCallback((d: boolean) => setDirty(d), []);

  if (campaign.isPending) {
    return (
      <div className="flex flex-col gap-4" aria-busy="true">
        <Skeleton className="h-24 w-full" />
        <Skeleton className="h-96 w-full" />
      </div>
    );
  }
  if (campaign.isError) return <Callout variant="danger">{problem(campaign.error)}</Callout>;
  const c = campaign.data;

  const update = (next: Campaign) => {
    queryClient.setQueryData(key, next);
    void queryClient.invalidateQueries({ queryKey: [...CAMPAIGNS_KEY, "list"] });
  };

  return (
    <div className="flex flex-col gap-6">
      <ActionBar campaign={c} dirty={dirty} ownEmail={ownEmail} onUpdated={update} />
      {c.status === "DRAFT" ? (
        <CampaignForm key={c.version} campaign={c} requiredLocales={requiredLocales} onSaved={update} onDirtyChange={onDirtyChange} />
      ) : (
        <Tabs defaultValue="delivery">
          <TabsList>
            <TabsTrigger value="delivery">
              {t("tabDelivery")}
            </TabsTrigger>
            <TabsTrigger value="recipients">
              {t("tabRecipients")}
            </TabsTrigger>
            <TabsTrigger value="content">
              {t("tabContent")}
            </TabsTrigger>
          </TabsList>
          <TabsContent value="delivery" className="mt-5">
            <Metrics campaign={c} />
          </TabsContent>
          <TabsContent value="recipients" className="mt-5">
            <Recipients campaignId={c.id} />
          </TabsContent>
          <TabsContent value="content" className="mt-5">
            <ReadOnlyContent campaign={c} />
          </TabsContent>
        </Tabs>
      )}
    </div>
  );
}

/* ---------------------------------------------------------------- actions */

function ActionBar({ campaign: c, dirty, ownEmail, onUpdated }: { campaign: Campaign; dirty: boolean; ownEmail: string; onUpdated: (c: Campaign) => void }) {
  const t = useTranslations("campaigns.detail");
  const instant = useInstant();
  const problem = useProblemMessage();
  const whenId = useId();
  const now = useNow({ updateInterval: 30_000 });
  const [testing, setTesting] = useState(false);
  const [scheduling, setScheduling] = useState(false);
  const [cancelling, setCancelling] = useState(false);
  const [mode, setMode] = useState<"now" | "later">("now");
  const [at, setAt] = useState("");
  const estimate = useQuery({
    queryKey: [...CAMPAIGNS_KEY, "estimate", c.id, c.version],
    queryFn: () => campaignsApi.preview(c.audience),
    enabled: scheduling,
  });
  const draft = c.status === "DRAFT";
  const cancellable = c.status === "DRAFT" || c.status === "SCHEDULED" || c.status === "SENDING";
  const atDate = at ? new Date(at) : null;
  const atOk = mode === "now" || (atDate !== null && !Number.isNaN(atDate.getTime()) && atDate.getTime() > now.getTime());

  const test = async () => {
    setTesting(true);
    try {
      await campaignsApi.test(c.id);
      toast.success(t("testSent", { email: ownEmail }));
    } catch (e) {
      toast.error(problem(e));
    } finally {
      setTesting(false);
    }
  };

  return (
    <section className="flex flex-col gap-4 rounded-lg border border-border bg-surface p-5 shadow-card">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between">
        <div className="flex min-w-0 flex-col gap-1.5">
          <div className="flex flex-wrap items-center gap-2">
            <h2 className="font-serif text-xl font-semibold break-words">{c.name}</h2>
            <CampaignStatusBadge status={c.status} />
          </div>
          <p className="text-sm text-muted">
            {c.scheduledAt ? t("scheduledFor", { at: instant(c.scheduledAt) }) : t("createdAt", { at: instant(c.createdAt) })}
            {c.finishedAt ? ` · ${t("finishedAt", { at: instant(c.finishedAt) })}` : ""}
          </p>
        </div>
        <div className="flex flex-wrap gap-2">
          <Button variant="secondary" size="sm" onClick={test} loading={testing} disabled={dirty}>
            <FlaskConical aria-hidden="true" />
            {t("testSend")}
          </Button>
          {draft ? (
            <Button size="sm" onClick={() => setScheduling(true)} disabled={dirty}>
              <Send aria-hidden="true" />
              {t("schedule")}
            </Button>
          ) : null}
          {cancellable ? (
            <Button variant="ghost" size="sm" onClick={() => setCancelling(true)}>
              <Ban aria-hidden="true" />
              {t("cancel")}
            </Button>
          ) : null}
        </div>
      </div>
      {dirty ? <Callout variant="warning">{t("saveFirst")}</Callout> : <p className="text-xs text-muted">{t("testHint", { email: ownEmail })}</p>}

      <ConfirmDialog
        open={scheduling}
        onOpenChange={(o) => {
          setScheduling(o);
          if (!o) {
            setMode("now");
            setAt("");
          }
        }}
        title={t("scheduleTitle")}
        description={
          estimate.data ? t("scheduleDescription", { count: estimate.data.count }) : estimate.isError ? problem(estimate.error) : t("estimating")
        }
        confirmLabel={mode === "now" ? t("sendNow") : t("scheduleConfirm")}
        confirmDisabled={!atOk || !estimate.data || estimate.data.count === 0}
        onConfirm={async () => {
          onUpdated(await campaignsApi.schedule(c.id, mode === "now" ? null : new Date(at).toISOString()));
          toast.success(mode === "now" ? t("queuedNow") : t("scheduled"));
        }}
      >
        <div className="flex flex-col gap-3">
          <FormField label={t("when")}>
            {(p) => (
              <Select<"now" | "later">
                {...p}
                value={mode}
                onValueChange={setMode}
                options={[
                  { value: "now", label: t("whenNow") },
                  { value: "later", label: t("whenLater") },
                ]}
              />
            )}
          </FormField>
          {mode === "later" ? (
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={whenId} required>
                {t("sendAt")}
              </Label>
              <Input id={whenId} type="datetime-local" value={at} onChange={(e) => setAt(e.target.value)} aria-invalid={at && !atOk ? true : undefined} />
              <p className="text-xs text-muted">{t("sendAtHint")}</p>
            </div>
          ) : null}
          <p className="flex items-start gap-2 text-xs text-muted">
            <CalendarClock className="mt-0.5 size-3.5 shrink-0" aria-hidden="true" />
            {t("throttleNote", { rate: c.effectiveRatePerMinute })}
          </p>
        </div>
      </ConfirmDialog>

      <ConfirmDialog
        open={cancelling}
        onOpenChange={setCancelling}
        title={t("cancelTitle")}
        description={c.status === "SENDING" ? t("cancelSendingDescription") : t("cancelDescription")}
        confirmLabel={t("cancelConfirm")}
        destructive
        onConfirm={async () => {
          onUpdated(await campaignsApi.cancel(c.id));
          toast.success(t("cancelled"));
        }}
      />
    </section>
  );
}

/* ---------------------------------------------------------------- metrics */

const METRIC_TONE: Partial<Record<CampaignMetric, string>> = {
  sent: "text-success",
  failed: "text-danger",
  skipped: "text-warning",
};

function Metrics({ campaign: c }: { campaign: Campaign }) {
  const t = useTranslations("campaigns.detail");
  const m = c.metrics ?? {};
  const total = m.total ?? c.recipientsTotal ?? 0;
  const sent = m.sent ?? 0;
  const done = sent + (m.failed ?? 0) + (m.skipped ?? 0) + (m.cancelled ?? 0);
  const pct = total > 0 ? Math.round((done / total) * 100) : 0;
  return (
    <div className="flex flex-col gap-5">
      {c.status === "SCHEDULED" ? <Callout variant="accent">{t("scheduledNotice")}</Callout> : null}
      <Card>
        <CardHeader>
          <CardTitle>{t("progressTitle")}</CardTitle>
          <CardDescription>{t("progressDescription", { rate: c.effectiveRatePerMinute })}</CardDescription>
        </CardHeader>
        <CardContent className="flex flex-col gap-4">
          <div
            role="progressbar"
            aria-label={t("progressTitle")}
            aria-valuemin={0}
            aria-valuemax={100}
            aria-valuenow={pct}
            aria-valuetext={t("progressText", { done, total })}
            className="h-3 w-full overflow-hidden rounded-full bg-surface-2"
          >
            <div className="h-full rounded-full bg-accent transition-[width]" style={{ width: `${pct}%` }} />
          </div>
          <p className="text-sm text-muted">{t("progressText", { done, total })}</p>
          <dl className="grid grid-cols-2 gap-3 sm:grid-cols-4 lg:grid-cols-7">
            {CAMPAIGN_METRICS.map((k) => (
              <div key={k} className="flex flex-col gap-0.5 rounded-md border border-border p-3">
                <dt className="text-xs text-muted">{t(`metrics.${k}`)}</dt>
                <dd className={cn("text-xl font-semibold tabular-nums", METRIC_TONE[k])}>{m[k] ?? 0}</dd>
              </div>
            ))}
          </dl>
          <p className="text-xs text-muted">{t("metricsNote")}</p>
        </CardContent>
      </Card>
    </div>
  );
}

/* ---------------------------------------------------------------- recipients */

const RECIPIENT_PAGE = 100;

function Recipients({ campaignId }: { campaignId: Uuid }) {
  const t = useTranslations("campaigns.detail");
  const tui = useTranslations("ui");
  const problem = useProblemMessage();
  const instant = useInstant();
  const [status, setStatus] = useState<"all" | RecipientStatus>("all");
  const [page, setPage] = useState(0);
  const list = useQuery({
    queryKey: [...CAMPAIGNS_KEY, "recipients", campaignId, status, page],
    queryFn: () => campaignsApi.recipients(campaignId, status === "all" ? undefined : status, page, RECIPIENT_PAGE),
  });
  const rows = list.data ?? [];

  return (
    <div className="flex flex-col gap-4">
      <FormField label={t("recipientStatus")} className="max-w-xs">
        {(p) => (
          <Select<"all" | RecipientStatus>
            {...p}
            value={status}
            onValueChange={(v) => {
              setStatus(v);
              setPage(0);
            }}
            options={[{ value: "all", label: t("recipientAll") }, ...RECIPIENT_STATUSES.map((s) => ({ value: s, label: t(`recipient.${s}`) }))]}
          />
        )}
      </FormField>
      {list.isError ? <Callout variant="danger">{problem(list.error)}</Callout> : null}
      <div className="overflow-x-auto rounded-lg border border-border bg-surface shadow-card">
        <table className="w-full border-collapse text-sm" aria-busy={list.isPending || undefined}>
          <caption className="sr-only">{t("recipientsCaption")}</caption>
          <thead className="bg-surface-2">
            <tr className="border-b border-border">
              <th scope="col" className="px-4 py-2.5 text-start font-medium">
                {t("colRecipient")}
              </th>
              <th scope="col" className="hidden px-4 py-2.5 text-start font-medium sm:table-cell">
                {t("colLanguage")}
              </th>
              <th scope="col" className="px-4 py-2.5 text-start font-medium">
                {t("colState")}
              </th>
              <th scope="col" className="hidden px-4 py-2.5 text-start font-medium md:table-cell">
                {t("colSentAt")}
              </th>
            </tr>
          </thead>
          <tbody className="divide-y divide-border">
            {list.isPending ? (
              <tr>
                <td colSpan={4} className="p-4">
                  <Skeleton className="h-10 w-full" />
                </td>
              </tr>
            ) : rows.length === 0 ? (
              <tr>
                <td colSpan={4} className="px-4 py-8 text-center text-muted">
                  {t("noRecipients")}
                </td>
              </tr>
            ) : (
              rows.map((r) => {
                const delivery = r.delivery === "SENT" ? "sent" : r.delivery === "FAILED" ? "failed" : null;
                return (
                  <tr key={r.id}>
                    <td className="px-4 py-3">
                      <span className="block font-medium">{[r.givenName, r.familyName].filter(Boolean).join(" ") || r.email}</span>
                      <span className="block text-xs break-all text-muted">{r.email}</span>
                    </td>
                    <td className="hidden px-4 py-3 uppercase sm:table-cell">{r.locale ?? "–"}</td>
                    <td className="px-4 py-3">
                      {delivery ? (
                        <Badge variant={delivery === "sent" ? "success" : "danger"}>{t(`delivery.${delivery}`)}</Badge>
                      ) : (
                        <Badge variant={r.status === "SKIPPED" ? "warning" : "outline"}>{t(`recipient.${r.status}`)}</Badge>
                      )}
                      {r.attempts && r.attempts > 1 ? <span className="ms-2 text-xs text-muted">{t("attempts", { count: r.attempts })}</span> : null}
                    </td>
                    <td className="hidden px-4 py-3 whitespace-nowrap md:table-cell">{instant(r.sentAt ?? r.queuedAt)}</td>
                  </tr>
                );
              })
            )}
          </tbody>
        </table>
      </div>
      <nav aria-label={tui("paginationLabel")} className="flex items-center justify-between gap-3">
        <Button variant="secondary" size="sm" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>
          <ChevronLeft aria-hidden="true" className="rtl:rotate-180" />
          {tui("previousPage")}
        </Button>
        <span className="text-sm text-muted">{t("pageNumber", { page: page + 1 })}</span>
        <Button variant="secondary" size="sm" disabled={rows.length < RECIPIENT_PAGE} onClick={() => setPage((p) => p + 1)}>
          {tui("nextPage")}
          <ChevronRight aria-hidden="true" className="rtl:rotate-180" />
        </Button>
      </nav>
    </div>
  );
}

/* ---------------------------------------------------------------- read-only content */

function ReadOnlyContent({ campaign: c }: { campaign: Campaign }) {
  const t = useTranslations("campaigns.detail");
  const ta = useTranslations("campaigns.audience");
  const tl = useTranslations("locale");
  const locale = useLocale();
  const { path } = useUnitNames();
  const positionLabel = useRefLabel("staff_position");
  const titleLabel = useRefLabel("academic_title");
  const a = c.audience;
  const criteria: { label: string; value: string }[] = [];
  if (a.unitIds?.length) criteria.push({ label: ta("units"), value: a.unitIds.map((id) => path(id) || id).join(", ") });
  if (a.staffPositions?.length) criteria.push({ label: ta("staffPositions"), value: a.staffPositions.map(positionLabel).join(", ") });
  if (a.academicTitles?.length) criteria.push({ label: ta("academicTitles"), value: a.academicTitles.map(titleLabel).join(", ") });
  if (a.roles?.length) criteria.push({ label: ta("roles"), value: a.roles.join(", ") });
  criteria.push({
    label: ta("personStatus"),
    value: (a.personStatuses?.length ? a.personStatuses : ["ACTIVE"]).map((s) => (s === "LEFT" ? ta("status.LEFT") : ta("status.ACTIVE"))).join(", "),
  });
  if (a.hasAccount !== null) criteria.push({ label: ta("hasAccount"), value: a.hasAccount ? ta("accountYes") : ta("accountNo") });
  if (a.hasOrcid !== null) criteria.push({ label: ta("hasOrcid"), value: a.hasOrcid ? ta("orcidYes") : ta("orcidNo") });

  const locales = (["tr", "en", "az"] as const).filter((l) => c.subject[l] || c.bodyText[l]);
  return (
    <div className="grid gap-5 lg:grid-cols-[minmax(0,2fr)_minmax(0,1fr)]">
      <Card>
        <CardHeader>
          <CardTitle>{t("contentTitle")}</CardTitle>
        </CardHeader>
        <CardContent className="flex flex-col gap-5">
          {locales.map((l) => (
            <article key={l} lang={l} className="flex flex-col gap-2 rounded-md border border-border p-4">
              <p className="text-xs font-semibold tracking-wider text-muted uppercase">{tl(l)}</p>
              <h3 className="font-medium">{c.subject[l] ?? resolveText(c.subject, locale)}</h3>
              <p className="text-sm leading-6 whitespace-pre-wrap">{c.bodyText[l] ?? resolveText(c.bodyText, locale)}</p>
            </article>
          ))}
        </CardContent>
      </Card>
      <Card>
        <CardHeader>
          <CardTitle>{t("audienceTitle")}</CardTitle>
        </CardHeader>
        <CardContent>
          <dl className="flex flex-col gap-3 text-sm">
            {criteria.map((cr) => (
              <div key={cr.label} className="flex flex-col gap-0.5">
                <dt className="text-muted">{cr.label}</dt>
                <dd>{cr.value}</dd>
              </div>
            ))}
          </dl>
        </CardContent>
      </Card>
    </div>
  );
}
