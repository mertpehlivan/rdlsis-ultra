"use client";

import { useLocale, useTranslations } from "next-intl";
import { useId, useState, useTransition } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Select } from "@/components/ui/select";
import { toast } from "@/components/ui/toast";
import { usePathname, useRouter } from "@/i18n/navigation";
import { isAppLocale } from "@/i18n/routing";
import { authApi } from "@/lib/api/endpoints";
import { LOCALE_CODES, type LocaleCode } from "@/lib/api/types";
import { useProblemMessage } from "@/lib/use-messages";

/** Preferred language (e-mails, default interface language); PUT /auth/me/preferences. */
export function LanguageForm({ current }: { current: string | null }) {
  const t = useTranslations("account");
  const tl = useTranslations("locale");
  const uiLocale = useLocale();
  const problem = useProblemMessage();
  const router = useRouter();
  const pathname = usePathname();
  const id = useId();
  const initial = LOCALE_CODES.find((l) => l === current) ?? "tr";
  const [value, setValue] = useState<LocaleCode>(initial);
  const [saved, setSaved] = useState<LocaleCode>(initial);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [, startTransition] = useTransition();

  const save = async () => {
    setPending(true);
    setError(null);
    try {
      await authApi.setPreferences(value);
      setSaved(value);
      toast.success(t("languageSaved"));
      startTransition(() => {
        if (value !== uiLocale && isAppLocale(value)) router.replace(pathname, { locale: value });
        else router.refresh();
      });
    } catch (e) {
      setError(problem(e));
    } finally {
      setPending(false);
    }
  };

  return (
    <div className="flex flex-col gap-2">
      <div className="flex flex-col gap-2 sm:flex-row sm:items-center">
        <Select<LocaleCode>
          id={id}
          aria-label={t("language")}
          value={value}
          onValueChange={setValue}
          className="sm:w-48"
          options={LOCALE_CODES.map((l) => ({ value: l, label: <span lang={l}>{tl(l)}</span> }))}
        />
        <Button variant="secondary" size="sm" onClick={save} loading={pending} disabled={value === saved}>
          {t("saveLanguage")}
        </Button>
      </div>
      {error ? <Callout variant="danger">{error}</Callout> : null}
    </div>
  );
}
