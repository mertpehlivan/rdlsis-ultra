"use client";

import { Mail, ShieldCheck, ShieldOff, UserRound } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useState, type FormEvent } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { Select } from "@/components/ui/select";
import { toast } from "@/components/ui/toast";
import { UserStatusBadge } from "@/features/users/user-status-badge";
import { peopleApi } from "@/lib/api/endpoints";
import { LOCALE_CODES, type LocaleCode, type PersonDetail } from "@/lib/api/types";
import { useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { useRefreshPerson } from "./person-query";

const EMAIL = /^[^@\s]+@[^@\s]+\.[^@\s]+$/;

export function AccountTab({ person, canInvite }: { person: PersonDetail; canInvite: boolean }) {
  const t = useTranslations("people");
  const tl = useTranslations("locale");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const uiLocale = useLocale();
  const refresh = useRefreshPerson(person.id);
  const user = person.user;
  const [email, setEmail] = useState(user?.email ?? person.email ?? "");
  const [locale, setLocale] = useState<LocaleCode>(LOCALE_CODES.find((l) => l === uiLocale) ?? "tr");
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [touched, setTouched] = useState(false);
  const emailOk = EMAIL.test(email.trim());

  const invite = async (e: FormEvent) => {
    e.preventDefault();
    setTouched(true);
    if (!emailOk) return;
    setPending(true);
    setError(null);
    try {
      await peopleApi.invite(person.id, email.trim(), locale);
      toast.success(t("invitationSent", { email: email.trim() }));
      await refresh();
    } catch (err) {
      setError(problem(err));
    } finally {
      setPending(false);
    }
  };

  const canSend = canInvite && (!user || user.status === "INVITED");

  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("tabs.account")}</CardTitle>
        <CardDescription>{t("accountDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-6">
        {user ? (
          <dl className="grid gap-4 text-sm sm:grid-cols-2">
            <div className="flex flex-col gap-1">
              <dt className="text-muted">{t("linkedAccount")}</dt>
              <dd className="flex items-center gap-2 font-medium">
                <UserRound className="size-4 text-muted" aria-hidden="true" />
                <span className="break-all">{user.email}</span>
              </dd>
            </div>
            <div className="flex flex-col gap-1">
              <dt className="text-muted">{t("accountStatus")}</dt>
              <dd>
                <UserStatusBadge status={user.status} />
              </dd>
            </div>
            <div className="flex flex-col gap-1">
              <dt className="text-muted">{t("accountMfa")}</dt>
              <dd>
                <Badge variant={user.mfaEnabled ? "success" : "outline"}>
                  {user.mfaEnabled ? <ShieldCheck aria-hidden="true" /> : <ShieldOff aria-hidden="true" />}
                  {user.mfaEnabled ? t("mfaOn") : t("mfaOff")}
                </Badge>
              </dd>
            </div>
            <div className="flex flex-col gap-1">
              <dt className="text-muted">{t("accountLanguage")}</dt>
              <dd lang={user.locale}>{LOCALE_CODES.find((l) => l === user.locale) ? tl(user.locale as LocaleCode) : user.locale}</dd>
            </div>
          </dl>
        ) : (
          <Callout variant="info" title={t("noAccountTitle")}>
            {t("noAccountBody")}
          </Callout>
        )}

        {canSend ? (
          <form onSubmit={invite} noValidate className="flex flex-col gap-5 rounded-md border border-border bg-surface-2/50 p-4 sm:p-5">
            <h3 className="font-serif text-base font-semibold">{user ? t("resendInvitation") : t("inviteTitle")}</h3>
            <p className="text-sm text-muted">{t("inviteBody")}</p>
            {error ? <Callout variant="danger">{error}</Callout> : null}
            <div className="grid gap-5 sm:grid-cols-2">
              <FormField label={t("email")} required error={touched && !emailOk ? vm("email") : undefined}>
                {(p) => (
                  <Input {...p} type="email" value={email} onChange={(e) => setEmail(e.target.value)} readOnly={!!user} className="read-only:bg-surface-2" />
                )}
              </FormField>
              <FormField label={t("invitationLanguage")}>
                {(p) => (
                  <Select<LocaleCode>
                    {...p}
                    value={locale}
                    onValueChange={setLocale}
                    options={LOCALE_CODES.map((l) => ({ value: l, label: <span lang={l}>{tl(l)}</span> }))}
                  />
                )}
              </FormField>
            </div>
            <div>
              <Button type="submit" loading={pending}>
                <Mail aria-hidden="true" />
                {user ? t("resendInvitation") : t("sendInvitation")}
              </Button>
            </div>
          </form>
        ) : !canInvite && !user ? (
          <Callout variant="info">{t("inviteNoPermission")}</Callout>
        ) : null}
      </CardContent>
    </Card>
  );
}
