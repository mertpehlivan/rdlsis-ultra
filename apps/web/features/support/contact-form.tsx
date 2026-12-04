"use client";

import { MailCheck, Send } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useCallback, useEffect, useRef, useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { FormField } from "@/components/ui/form-field";
import { Input, Textarea } from "@/components/ui/input";
import { Select } from "@/components/ui/select";
import { contactApi } from "@/lib/api/endpoints";
import { isApiError } from "@/lib/api/errors";
import type { ContactToken } from "@/lib/api/ops-types";
import { useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { CORE_CATEGORIES, useContactCategories, useCoreCategoryLabel } from "./support-shared";

const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

type Issued = ContactToken & { receivedAt: number };

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

/**
 * Anonymous contact form (no captcha): a signed time token from the API (too fast = bot, too old =
 * stale), a honeypot field people never see, and e-mail verification before staff can read the
 * message. The client waits out the minimum form age instead of failing a fast typist.
 */
export function ContactForm() {
  const t = useTranslations("contact");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const locale = useLocale();
  const categoryLabel = useCoreCategoryLabel();
  // The institution's own categories (reference list support_category); the core list only while they load or if the call fails.
  const categories = useContactCategories();
  const categoryOptions =
    categories.data && categories.data.length > 0
      ? categories.data.map((c) => ({ value: c.code, label: c.label || c.code }))
      : CORE_CATEGORIES.map((c) => ({ value: c, label: categoryLabel(c) }));
  const [form, setForm] = useState({ name: "", email: "", categoryCode: "", subject: "", body: "" });
  // "Other" by default when the institution offers it, else the last category of the list.
  const categoryCode = categoryOptions.some((o) => o.value === form.categoryCode)
    ? form.categoryCode
    : (categoryOptions.find((o) => o.value === "core:other") ?? categoryOptions[categoryOptions.length - 1])?.value ?? "core:other";
  const [honeypot, setHoneypot] = useState("");
  const [touched, setTouched] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [sentTo, setSentTo] = useState<string | null>(null);
  const token = useRef<Issued | null>(null);
  const doneRef = useRef<HTMLHeadingElement>(null);

  const fetchToken = useCallback(async () => {
    const issued = await contactApi.token();
    token.current = { ...issued, receivedAt: Date.now() };
    return token.current;
  }, []);

  useEffect(() => {
    fetchToken().catch(() => undefined);
  }, [fetchToken]);

  useEffect(() => {
    if (sentTo) doneRef.current?.focus();
  }, [sentTo]);

  const emailOk = EMAIL.test(form.email.trim());
  const valid = emailOk && !!form.subject.trim() && !!form.body.trim();

  /** A token old enough to be accepted and young enough not to expire in flight. */
  const readyToken = async (): Promise<Issued> => {
    let issued = token.current;
    if (!issued || Date.now() - issued.receivedAt > (issued.maxSeconds - 60) * 1000) {
      issued = await fetchToken();
    }
    const wait = issued.minSeconds * 1000 + 500 - (Date.now() - issued.receivedAt);
    if (wait > 0) await sleep(wait);
    return issued;
  };

  const send = async (retry: boolean): Promise<void> => {
    const issued = await readyToken();
    try {
      await contactApi.submit({
        token: issued.token,
        website: honeypot,
        name: form.name.trim() || null,
        email: form.email.trim(),
        categoryCode,
        subject: form.subject.trim(),
        body: form.body.trim(),
        locale,
      });
      token.current = null;
    } catch (e) {
      const code = isApiError(e) ? e.code : null;
      // Tokens are single use and time-bound: get a fresh one and try once more.
      if (retry && (code === "form_submitted_too_fast" || code === "form_token_used" || code === "form_token_expired" || code === "invalid_form_token")) {
        token.current = null;
        return send(false);
      }
      throw e;
    }
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setTouched(true);
    if (!valid) return;
    setPending(true);
    setError(null);
    try {
      await send(true);
      setSentTo(form.email.trim());
    } catch (err) {
      setError(isApiError(err) && err.code === "too_many_requests" ? t("rateLimited") : problem(err));
    } finally {
      setPending(false);
    }
  };

  if (sentTo) {
    return (
      <section role="status" aria-labelledby="contact-done" className="flex flex-col gap-4 self-start rounded-lg border border-success/30 bg-success-soft p-6">
        <div className="flex items-start gap-3">
          <MailCheck className="mt-1 size-6 shrink-0 text-success" aria-hidden="true" />
          <div className="flex flex-col gap-2">
            <h2 id="contact-done" ref={doneRef} tabIndex={-1} className="font-serif text-xl font-semibold outline-none">
              {t("sentTitle")}
            </h2>
            <p className="leading-7">{t("sentBody", { email: sentTo })}</p>
            <p className="text-sm text-muted">{t("sentHint")}</p>
          </div>
        </div>
      </section>
    );
  }

  return (
    <form onSubmit={submit} noValidate className="relative flex flex-col gap-5" aria-describedby="contact-privacy">
      {error ? <Callout variant="danger">{error}</Callout> : null}
      <div className="grid gap-5 sm:grid-cols-2">
        <FormField label={t("name")} hint={t("nameHint")}>
          {(p) => <Input {...p} autoComplete="name" maxLength={200} value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} />}
        </FormField>
        <FormField
          label={t("email")}
          hint={t("emailHint")}
          required
          error={touched && !emailOk ? vm(form.email.trim() ? "email" : "required") : undefined}
        >
          {(p) => (
            <Input
              {...p}
              type="email"
              autoComplete="email"
              inputMode="email"
              maxLength={320}
              value={form.email}
              onChange={(e) => setForm({ ...form, email: e.target.value })}
            />
          )}
        </FormField>
      </div>
      <FormField label={t("category")}>
        {(p) => (
          <Select<string>
            {...p}
            value={categoryCode}
            onValueChange={(v) => setForm({ ...form, categoryCode: v })}
            options={categoryOptions}
          />
        )}
      </FormField>
      <FormField label={t("subject")} required error={touched && !form.subject.trim() ? vm("required") : undefined}>
        {(p) => <Input {...p} maxLength={300} value={form.subject} onChange={(e) => setForm({ ...form, subject: e.target.value })} />}
      </FormField>
      <FormField label={t("message")} hint={t("messageHint")} required error={touched && !form.body.trim() ? vm("required") : undefined}>
        {(p) => <Textarea {...p} rows={8} maxLength={10000} value={form.body} onChange={(e) => setForm({ ...form, body: e.target.value })} />}
      </FormField>

      {/* Honeypot: off-screen, hidden from assistive technology and the tab order; people leave it empty. */}
      <div aria-hidden="true" className="pointer-events-none absolute -start-[9999px] top-auto h-px w-px overflow-hidden opacity-0">
        <label htmlFor="contact-website">{t("honeypotLabel")}</label>
        <input
          id="contact-website"
          name="website"
          type="text"
          tabIndex={-1}
          autoComplete="off"
          value={honeypot}
          onChange={(e) => setHoneypot(e.target.value)}
        />
      </div>

      <p id="contact-privacy" className="text-xs leading-5 text-muted">
        {t("privacyNote")}
      </p>
      <div className="flex flex-col gap-2 sm:flex-row sm:items-center sm:justify-end">
        {pending ? (
          <p className="text-sm text-muted" aria-live="polite">
            {t("sending")}
          </p>
        ) : null}
        <Button type="submit" loading={pending}>
          <Send aria-hidden="true" />
          {t("submit")}
        </Button>
      </div>
    </form>
  );
}
