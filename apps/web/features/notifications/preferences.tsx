"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card";
import { FormField } from "@/components/ui/form-field";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { Switch } from "@/components/ui/switch";
import { toast } from "@/components/ui/toast";
import { emailPreferencesApi, notificationsApi } from "@/lib/api/endpoints";
import {
  DIGEST_OPTIONS,
  MAIL_CATEGORIES,
  NOTIFICATION_TYPES,
  STATS_DIGEST_OPTIONS,
  type DigestOption,
  type EmailPreferences,
  type MailCategory,
  type NotificationChannel,
  type NotificationPreferences,
  type StatsDigestOption,
} from "@/lib/api/ops-types";
import { useProblemMessage } from "@/lib/use-messages";

const PREFS_KEY = ["me", "notification-preferences"] as const;
const EMAIL_KEY = ["me", "email-preferences"] as const;

/**
 * Notification channels per type and digest frequency (the signed-in user's own settings). The server
 * returns only the types the account can receive (support-desk types for support staff only).
 */
export function NotificationPreferencesCard() {
  const problem = useProblemMessage();
  const prefs = useQuery({ queryKey: PREFS_KEY, queryFn: notificationsApi.preferences });
  if (prefs.isPending) return <Skeleton className="h-96 w-full" />;
  if (prefs.isError) return <Callout variant="danger">{problem(prefs.error)}</Callout>;
  return <NotificationPreferencesForm key={JSON.stringify(prefs.data)} initial={prefs.data} />;
}

function NotificationPreferencesForm({ initial }: { initial: NotificationPreferences }) {
  const t = useTranslations("notifications.prefs");
  const tt = useTranslations("notifications.typeNames");
  const tc = useTranslations("common");
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const [types, setTypes] = useState<Record<string, NotificationChannel>>(initial.types);
  const [digest, setDigest] = useState<DigestOption>(initial.digest);
  const [statsDigest, setStatsDigest] = useState<StatsDigestOption>(initial.statsDigest);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const dirty =
    digest !== initial.digest ||
    statsDigest !== initial.statsDigest ||
    JSON.stringify(types) !== JSON.stringify(initial.types);

  const set = (type: string, channel: keyof NotificationChannel, value: boolean) =>
    setTypes((prev) => ({ ...prev, [type]: { ...(prev[type] ?? { inApp: false, email: false }), [channel]: value } }));

  const save = async () => {
    setPending(true);
    setError(null);
    try {
      const saved = await notificationsApi.savePreferences({ types, digest, statsDigest });
      queryClient.setQueryData(PREFS_KEY, saved);
      toast.success(tc("saved"));
    } catch (e) {
      setError(problem(e));
    } finally {
      setPending(false);
    }
  };

  const known = NOTIFICATION_TYPES.filter((type) => types[type]);

  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("title")}</CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-6">
        {error ? <Callout variant="danger">{error}</Callout> : null}
        <div className="overflow-x-auto rounded-md border border-border">
          <table className="w-full border-collapse text-sm">
            <caption className="sr-only">{t("tableCaption")}</caption>
            <thead className="bg-surface-2">
              <tr className="border-b border-border">
                <th scope="col" className="px-4 py-2.5 text-start font-medium">
                  {t("colType")}
                </th>
                <th scope="col" className="w-28 px-4 py-2.5 text-center font-medium">
                  {t("colInApp")}
                </th>
                <th scope="col" className="w-28 px-4 py-2.5 text-center font-medium">
                  {t("colEmail")}
                </th>
              </tr>
            </thead>
            <tbody className="divide-y divide-border">
              {known.map((type) => {
                const ch = types[type];
                return (
                  <tr key={type}>
                    <th scope="row" className="px-4 py-3 text-start font-normal">
                      <span className="font-medium">{tt(`${type}.label`)}</span>
                      <span className="block text-xs text-muted">{tt(`${type}.hint`)}</span>
                    </th>
                    <td className="px-4 py-3 text-center">
                      <Switch
                        checked={ch.inApp}
                        onCheckedChange={(v) => set(type, "inApp", v)}
                        aria-label={t("inAppFor", { type: tt(`${type}.label`) })}
                      />
                    </td>
                    <td className="px-4 py-3 text-center">
                      <Switch
                        checked={ch.email}
                        onCheckedChange={(v) => set(type, "email", v)}
                        aria-label={t("emailFor", { type: tt(`${type}.label`) })}
                      />
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
        <div className="grid gap-5 sm:grid-cols-2">
          <FormField label={t("digest")} hint={t("digestHint")}>
            {(p) => (
              <Select<DigestOption>
                {...p}
                value={digest}
                onValueChange={setDigest}
                options={DIGEST_OPTIONS.map((o) => ({ value: o, label: t(`digestOption.${o}`) }))}
              />
            )}
          </FormField>
          <FormField label={t("statsDigest")} hint={t("statsDigestHint")}>
            {(p) => (
              <Select<StatsDigestOption>
                {...p}
                value={statsDigest}
                onValueChange={setStatsDigest}
                options={STATS_DIGEST_OPTIONS.map((o) => ({ value: o, label: t(`statsDigestOption.${o}`) }))}
              />
            )}
          </FormField>
        </div>
      </CardContent>
      <CardFooter className="justify-end">
        <Button onClick={save} loading={pending} disabled={!dirty}>
          {tc("save")}
        </Button>
      </CardFooter>
    </Card>
  );
}

/** Non-essential e-mail categories; service mails (security, support, invitations) cannot be switched off. */
export function EmailPreferencesCard() {
  const problem = useProblemMessage();
  const prefs = useQuery({ queryKey: EMAIL_KEY, queryFn: emailPreferencesApi.mine });
  if (prefs.isPending) return <Skeleton className="h-72 w-full" />;
  if (prefs.isError) return <Callout variant="danger">{problem(prefs.error)}</Callout>;
  return <EmailPreferencesForm key={JSON.stringify(prefs.data)} initial={prefs.data} />;
}

function EmailPreferencesForm({ initial }: { initial: EmailPreferences }) {
  const t = useTranslations("notifications.email");
  const tc = useTranslations("common");
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const [subscribed, setSubscribed] = useState<Record<MailCategory, boolean>>(() => {
    const out = {} as Record<MailCategory, boolean>;
    for (const c of MAIL_CATEGORIES) out[c] = initial.subscribed[c] !== false;
    return out;
  });
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const dirty = MAIL_CATEGORIES.some((c) => subscribed[c] !== (initial.subscribed[c] !== false));

  const save = async () => {
    setPending(true);
    setError(null);
    try {
      const saved = await emailPreferencesApi.update(subscribed);
      queryClient.setQueryData(EMAIL_KEY, saved);
      toast.success(tc("saved"));
    } catch (e) {
      setError(problem(e));
    } finally {
      setPending(false);
    }
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("title")}</CardTitle>
        <CardDescription>{t("description", { email: initial.email })}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-5">
        {error ? <Callout variant="danger">{error}</Callout> : null}
        <ul className="flex flex-col divide-y divide-border rounded-md border border-border">
          {MAIL_CATEGORIES.map((c) => (
            <li key={c} className="flex items-start justify-between gap-4 p-4">
              <div className="flex min-w-0 flex-col gap-0.5">
                <label htmlFor={`mail-${c}`} className="text-sm font-medium">
                  {t(`categories.${c}.label`)}
                </label>
                <p id={`mail-${c}-hint`} className="text-xs leading-5 text-muted">
                  {t(`categories.${c}.hint`)}
                </p>
              </div>
              <Switch
                id={`mail-${c}`}
                aria-describedby={`mail-${c}-hint`}
                checked={subscribed[c]}
                onCheckedChange={(v) => setSubscribed((prev) => ({ ...prev, [c]: v }))}
              />
            </li>
          ))}
        </ul>
        <Callout variant="info">{t("serviceMailNote")}</Callout>
      </CardContent>
      <CardFooter className="justify-end">
        <Button onClick={save} loading={pending} disabled={!dirty}>
          {tc("save")}
        </Button>
      </CardFooter>
    </Card>
  );
}
