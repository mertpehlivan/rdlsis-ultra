"use client";

import { useTranslations } from "next-intl";
import type { ReactNode } from "react";
import { Controller, useFormContext, useWatch } from "react-hook-form";
import { Checkbox } from "@/components/ui/checkbox";
import { FieldGroup, FormField } from "@/components/ui/form-field";
import { Input, Textarea } from "@/components/ui/input";
import { LocalizedTextInput } from "@/components/ui/localized-text-input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import type { LocaleCode, RegionProfile } from "@/lib/api/types";
import { useValidationMessage } from "@/lib/use-messages";
import type { InstitutionFormValues } from "@/lib/validation";
import { AccentPreview } from "./accent-preview";
import { fallbackChainFor, LOCALE_ORDER, REGION_DEFAULTS } from "./institution-form-model";

export interface InstitutionRoot {
  institution: InstitutionFormValues;
}

function Section({ title, level, children }: { title: string; level: 2 | 3; children: ReactNode }) {
  const Heading = level === 2 ? "h2" : "h3";
  return (
    <section className="flex flex-col gap-5">
      <Heading className="border-b border-border pb-2 font-serif text-base font-semibold">{title}</Heading>
      {children}
    </section>
  );
}

/**
 * The SettingsData editor shared by the setup wizard and the institution settings page.
 * Must be rendered inside a FormProvider whose values contain `institution`.
 */
export function InstitutionFields({
  applyRegionDefaults = false,
  headingLevel = 2,
}: {
  applyRegionDefaults?: boolean;
  /** Section heading level: 2 directly under the page title, 3 inside a titled wizard step. */
  headingLevel?: 2 | 3;
}) {
  const t = useTranslations("institutionForm");
  const tl = useTranslations("locale");
  const vm = useValidationMessage();
  const {
    control,
    register,
    setValue,
    formState: { errors },
  } = useFormContext<InstitutionRoot>();
  const e = errors.institution;
  const requiredLocales = useWatch({ control, name: "institution.requiredLocales" }) as LocaleCode[];
  const defaultLocale = useWatch({ control, name: "institution.defaultLocale" });
  const primaryColor = useWatch({ control, name: "institution.primaryColor" });

  const localeOptions = LOCALE_ORDER.map((l) => ({ value: l, label: <span lang={l}>{tl(l)}</span> }));

  return (
    <div className="flex flex-col gap-10">
      <Section level={headingLevel} title={t("sectionIdentity")}>
        <Controller
          control={control}
          name="institution.name"
          render={({ field }) => (
            <LocalizedTextInput
              label={t("name")}
              hint={t("nameHint")}
              value={field.value}
              onChange={field.onChange}
              required={requiredLocales}
              error={vm(e?.name?.message ?? e?.name?.root?.message)}
              maxLength={300}
            />
          )}
        />
        <div className="grid gap-5 sm:grid-cols-2">
          <FormField label={t("shortName")} hint={t("shortNameHint")} error={vm(e?.shortName?.message)}>
            {(p) => <Input {...p} {...register("institution.shortName")} maxLength={40} />}
          </FormField>
          <FormField label={t("rorId")} hint={t("rorIdHint")} error={vm(e?.rorId?.message)}>
            {(p) => (
              <Input {...p} {...register("institution.rorId")} inputMode="url" spellCheck={false} autoComplete="off" />
            )}
          </FormField>
          <FormField label={t("regionProfile")} hint={t("regionProfileHint")} required>
            {(p) => (
              <Controller
                control={control}
                name="institution.regionProfile"
                render={({ field }) => (
                  <Select<RegionProfile>
                    {...p}
                    value={field.value}
                    onValueChange={(v) => {
                      field.onChange(v);
                      if (applyRegionDefaults) {
                        const d = REGION_DEFAULTS[v];
                        setValue("institution.countryCode", d.countryCode, { shouldDirty: true });
                        setValue("institution.defaultLocale", d.defaultLocale, { shouldDirty: true });
                        setValue("institution.requiredLocales", d.requiredLocales, { shouldDirty: true });
                      }
                    }}
                    options={[
                      { value: "TR", label: t("regionTR") },
                      { value: "AZ", label: t("regionAZ") },
                    ]}
                  />
                )}
              />
            )}
          </FormField>
          <FormField
            label={t("countryCode")}
            hint={t("countryCodeHint")}
            error={vm(e?.countryCode?.message)}
            required
          >
            {(p) => (
              <Input
                {...p}
                {...register("institution.countryCode", {
                  setValueAs: (v: string) => v.toUpperCase(),
                })}
                maxLength={2}
                autoComplete="country"
                className="uppercase"
              />
            )}
          </FormField>
        </div>
      </Section>

      <Section level={headingLevel} title={t("sectionLanguages")}>
        <div className="grid gap-5 sm:grid-cols-2">
          <Controller
            control={control}
            name="institution.requiredLocales"
            render={({ field }) => (
              <FieldGroup
                legend={t("requiredLocales")}
                hint={t("requiredLocalesHint")}
                error={vm(e?.requiredLocales?.message)}
                required
              >
                <div className="flex flex-wrap gap-x-6 gap-y-3">
                  {LOCALE_ORDER.map((l) => {
                    const id = `required-${l}`;
                    const checked = field.value.includes(l);
                    return (
                      <div key={l} className="flex items-center gap-2">
                        <Checkbox
                          id={id}
                          checked={checked}
                          onCheckedChange={(v) =>
                            field.onChange(
                              v === true ? [...field.value, l] : field.value.filter((x: LocaleCode) => x !== l),
                            )
                          }
                        />
                        <label htmlFor={id} lang={l} className="text-sm">
                          {tl(l)}
                        </label>
                      </div>
                    );
                  })}
                </div>
              </FieldGroup>
            )}
          />
          <FormField
            label={t("defaultLocale")}
            hint={t("defaultLocaleHint")}
            error={vm(e?.defaultLocale?.message)}
            required
          >
            {(p) => (
              <Controller
                control={control}
                name="institution.defaultLocale"
                render={({ field }) => (
                  <Select<LocaleCode> {...p} value={field.value} onValueChange={field.onChange} options={localeOptions} />
                )}
              />
            )}
          </FormField>
        </div>
        <div className="flex flex-col gap-1.5">
          <p className="text-sm font-medium">{t("fallbackChain")}</p>
          <ol className="flex flex-wrap items-center gap-2 text-sm">
            {fallbackChainFor(defaultLocale).map((l, i) => (
              <li key={l} className="flex items-center gap-2">
                {i > 0 ? (
                  <span aria-hidden="true" className="text-muted">
                    →
                  </span>
                ) : null}
                <span lang={l} className="rounded-md border border-border bg-surface-2 px-2 py-0.5">
                  {tl(l)}
                </span>
              </li>
            ))}
          </ol>
          <p className="text-xs text-muted">{t("fallbackChainHint")}</p>
        </div>
      </Section>

      <Section level={headingLevel} title={t("sectionBranding")}>
        <div className="grid gap-6 lg:grid-cols-[minmax(0,1fr)_minmax(0,1.4fr)]">
          <Controller
            control={control}
            name="institution.primaryColor"
            render={({ field }) => (
              <FormField
                label={t("primaryColor")}
                hint={t("primaryColorHint")}
                error={vm(e?.primaryColor?.message)}
                required
              >
                {(p) => (
                  <div className="flex items-center gap-2">
                    <input
                      type="color"
                      aria-label={t("colorPicker")}
                      value={/^#[0-9a-fA-F]{6}$/.test(field.value) ? field.value : "#000000"}
                      onChange={(ev) => field.onChange(ev.target.value)}
                      className="h-10 w-12 shrink-0 cursor-pointer rounded-md border border-input bg-surface p-1"
                    />
                    <Input
                      {...p}
                      value={field.value}
                      onChange={(ev) => field.onChange(ev.target.value.trim())}
                      onBlur={field.onBlur}
                      maxLength={7}
                      spellCheck={false}
                      className="font-mono uppercase"
                    />
                  </div>
                )}
              </FormField>
            )}
          />
          <AccentPreview color={primaryColor} />
        </div>
      </Section>

      <Section level={headingLevel} title={t("sectionContact")}>
        <div className="grid gap-5 sm:grid-cols-2">
          <FormField label={t("publicBaseUrl")} hint={t("publicBaseUrlHint")} error={vm(e?.publicBaseUrl?.message)}>
            {(p) => <Input {...p} {...register("institution.publicBaseUrl")} type="url" inputMode="url" spellCheck={false} />}
          </FormField>
          <FormField label={t("contactEmail")} error={vm(e?.contactEmail?.message)}>
            {(p) => <Input {...p} {...register("institution.contactEmail")} type="email" autoComplete="email" />}
          </FormField>
        </div>
        <FormField label={t("nameVariants")} hint={t("nameVariantsHint")}>
          {(p) => <Textarea {...p} {...register("institution.nameVariants")} rows={4} spellCheck={false} />}
        </FormField>
      </Section>

      <Section level={headingLevel} title={t("sectionPrivacy")}>
        <Controller
          control={control}
          name="institution.publicProfileDefault"
          render={({ field }) => (
            <div className="flex items-start gap-3 rounded-md border border-border p-4">
              <Switch
                id="institution-public-profile-default"
                checked={field.value}
                onCheckedChange={field.onChange}
                aria-describedby="institution-public-profile-default-hint"
              />
              <div className="flex flex-col gap-1">
                <Label htmlFor="institution-public-profile-default">{t("publicProfileDefault")}</Label>
                <p id="institution-public-profile-default-hint" className="text-xs leading-5 text-muted">
                  {t("publicProfileDefaultHint")}
                </p>
              </div>
            </div>
          )}
        />
      </Section>
    </div>
  );
}
