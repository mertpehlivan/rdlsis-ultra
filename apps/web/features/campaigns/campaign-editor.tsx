"use client";

import { useQueryClient } from "@tanstack/react-query";
import { Braces, Save } from "lucide-react";
import { useTranslations } from "next-intl";
import { useEffect, useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { LocalizedTextInput, type LocalizedValue } from "@/components/ui/localized-text-input";
import { toast } from "@/components/ui/toast";
import { campaignsApi } from "@/lib/api/endpoints";
import type { Audience, Campaign, CampaignInput } from "@/lib/api/ops-types";
import type { LocaleCode } from "@/lib/api/types";
import { fromLocalizedValue, toLocalizedValue } from "@/lib/localized";
import { useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { AudienceBuilder, AudiencePreviewPanel, EMPTY_AUDIENCE } from "./audience-builder";
import { CAMPAIGN_VARIABLES, CAMPAIGNS_KEY } from "./campaign-shared";

type FormState = {
  name: string;
  subject: LocalizedValue;
  bodyText: LocalizedValue;
  audience: Audience;
  rate: string;
};

function toForm(c: Campaign | null): FormState {
  return {
    name: c?.name ?? "",
    subject: toLocalizedValue(c?.subject),
    bodyText: toLocalizedValue(c?.bodyText),
    audience: c?.audience ?? EMPTY_AUDIENCE,
    rate: c?.ratePerMinute ? String(c.ratePerMinute) : "",
  };
}

function filled(v: LocalizedValue) {
  return v.tr.trim() || v.en.trim() || v.az.trim();
}

export interface CampaignFormProps {
  campaign: Campaign | null;
  requiredLocales: readonly LocaleCode[];
  onSaved: (c: Campaign) => void;
  onDirtyChange?: (dirty: boolean) => void;
}

/** Draft editor: name, subject and plain-text body per language, audience, throttle. */
export function CampaignForm({ campaign, requiredLocales, onSaved, onDirtyChange }: CampaignFormProps) {
  const t = useTranslations("campaigns.editor");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const [initial] = useState(() => JSON.stringify(toForm(campaign)));
  const [form, setForm] = useState<FormState>(() => toForm(campaign));
  const [touched, setTouched] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const dirty = JSON.stringify(form) !== initial;

  useEffect(() => {
    onDirtyChange?.(dirty);
  }, [dirty, onDirtyChange]);

  const missing = (v: LocalizedValue) => requiredLocales.some((l) => !v[l].trim());
  const rateOk = form.rate.trim() === "" || (/^\d+$/.test(form.rate.trim()) && Number(form.rate) >= 1 && Number(form.rate) <= 10000);
  const valid = !!form.name.trim() && filled(form.subject) && filled(form.bodyText) && !missing(form.subject) && !missing(form.bodyText) && rateOk;

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setTouched(true);
    if (!valid) return;
    const body: CampaignInput = {
      name: form.name.trim(),
      subject: fromLocalizedValue(form.subject),
      bodyText: fromLocalizedValue(form.bodyText),
      bodyHtml: campaign?.bodyHtml ?? null,
      audience: form.audience,
      ratePerMinute: form.rate.trim() ? Number(form.rate) : null,
    };
    setPending(true);
    setError(null);
    try {
      const saved = campaign ? await campaignsApi.update(campaign.id, campaign.version, body) : await campaignsApi.create(body);
      await queryClient.invalidateQueries({ queryKey: CAMPAIGNS_KEY });
      toast.success(t("saved"));
      onDirtyChange?.(false);
      onSaved(saved);
    } catch (err) {
      setError(problem(err));
    } finally {
      setPending(false);
    }
  };

  return (
    <form onSubmit={submit} noValidate className="flex flex-col gap-6">
      {error ? <Callout variant="danger">{error}</Callout> : null}
      <Card>
        <CardHeader>
          <CardTitle>{t("contentTitle")}</CardTitle>
          <CardDescription>{t("contentDescription")}</CardDescription>
        </CardHeader>
        <CardContent className="flex flex-col gap-5">
          <FormField label={t("name")} hint={t("nameHint")} required error={touched && !form.name.trim() ? vm("required") : undefined}>
            {(p) => <Input {...p} maxLength={200} value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} />}
          </FormField>
          <LocalizedTextInput
            label={t("subject")}
            value={form.subject}
            onChange={(subject) => setForm({ ...form, subject })}
            required={requiredLocales}
            maxLength={300}
            error={touched && (!filled(form.subject) || missing(form.subject)) ? vm("missingTranslations") : undefined}
          />
          <LocalizedTextInput
            label={t("body")}
            hint={t("bodyHint")}
            value={form.bodyText}
            onChange={(bodyText) => setForm({ ...form, bodyText })}
            required={requiredLocales}
            multiline
            error={touched && (!filled(form.bodyText) || missing(form.bodyText)) ? vm("missingTranslations") : undefined}
          />
          <div className="flex flex-col gap-2 rounded-md border border-border bg-surface-2/60 p-4">
            <p className="flex items-center gap-2 text-sm font-medium">
              <Braces className="size-4 text-accent" aria-hidden="true" />
              {t("variablesTitle")}
            </p>
            <dl className="grid gap-x-6 gap-y-1.5 text-sm sm:grid-cols-2">
              {CAMPAIGN_VARIABLES.map((v) => (
                <div key={v} className="flex flex-wrap items-baseline gap-2">
                  <dt>
                    <code className="rounded bg-surface px-1.5 py-0.5 font-mono text-xs">{`{{${v}}}`}</code>
                  </dt>
                  <dd className="text-muted">{t(`variables.${v}`)}</dd>
                </div>
              ))}
            </dl>
            <p className="text-xs text-muted">{t("variablesNote")}</p>
          </div>
          {campaign?.bodyHtml ? <Callout variant="info">{t("htmlKept")}</Callout> : null}
        </CardContent>
      </Card>

      <Card>
        <CardHeader>
          <CardTitle>{t("audienceTitle")}</CardTitle>
          <CardDescription>{t("audienceDescription")}</CardDescription>
        </CardHeader>
        <CardContent className="flex flex-col gap-5">
          <AudienceBuilder value={form.audience} onChange={(audience) => setForm({ ...form, audience })} />
          <AudiencePreviewPanel audience={form.audience} />
        </CardContent>
      </Card>

      <Card>
        <CardHeader>
          <CardTitle>{t("deliveryTitle")}</CardTitle>
        </CardHeader>
        <CardContent>
          <FormField label={t("rate")} hint={t("rateHint")} error={touched && !rateOk ? vm("invalid") : undefined} className="max-w-xs">
            {(p) => <Input {...p} inputMode="numeric" value={form.rate} onChange={(e) => setForm({ ...form, rate: e.target.value })} />}
          </FormField>
        </CardContent>
      </Card>

      <div className="sticky bottom-0 z-10 -mx-1 flex flex-col-reverse gap-2 border-t border-border bg-bg/90 px-1 py-3 backdrop-blur sm:flex-row sm:items-center sm:justify-end">
        {dirty ? <p className="text-sm text-muted sm:me-auto">{t("unsaved")}</p> : null}
        <Button type="submit" loading={pending} disabled={campaign !== null && !dirty}>
          <Save aria-hidden="true" />
          {campaign ? t("saveDraft") : t("createDraft")}
        </Button>
      </div>
    </form>
  );
}
