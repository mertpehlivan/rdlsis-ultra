"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useId, useState } from "react";
import { Controller, useForm } from "react-hook-form";
import { z } from "@/lib/zod";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card";
import { FormField } from "@/components/ui/form-field";
import { Input, Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { LocalizedTextInput } from "@/components/ui/localized-text-input";
import { Select } from "@/components/ui/select";
import { Switch } from "@/components/ui/switch";
import { toast } from "@/components/ui/toast";
import { isApiError } from "@/lib/api/errors";
import { peopleApi } from "@/lib/api/endpoints";
import type { LocaleCode, LocalizedText, PersonDetail } from "@/lib/api/types";
import { fromLocalizedValue, toLocalizedValue } from "@/lib/localized";
import { applyServerFieldErrors, useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { LIMITS, optionalEmailField, requiredText } from "@/lib/validation";
import { useRefreshPerson } from "./person-query";

const GENDERS = ["female", "male", "other"] as const;
type GenderChoice = (typeof GENDERS)[number] | "unset";

const localized = z.object({ tr: z.string(), en: z.string(), az: z.string() });
const schema = z.object({
  givenName: requiredText().max(LIMITS.nameMax, { error: "nameTooLong" }),
  familyName: requiredText().max(LIMITS.nameMax, { error: "nameTooLong" }),
  patronymic: z.string().trim().max(LIMITS.nameMax, { error: "nameTooLong" }),
  email: optionalEmailField(),
  gender: z.enum(["female", "male", "other", "unset"]),
  birthYear: z
    .string()
    .trim()
    .refine((v) => v === "" || (/^\d{4}$/.test(v) && Number(v) >= 1900 && Number(v) <= 2100), { error: "invalid" }),
  publicProfile: z.boolean(),
  variants: z.string(),
  biography: localized,
  researchInterests: localized,
});
type Values = z.input<typeof schema>;

function orNull(t: LocalizedText): LocalizedText | null {
  return t.tr || t.en || t.az ? t : null;
}

function toValues(p: PersonDetail): Values {
  const gender = GENDERS.find((g) => g === p.gender) ?? "unset";
  return {
    givenName: p.givenName,
    familyName: p.familyName,
    patronymic: p.patronymic ?? "",
    email: p.email ?? "",
    gender,
    birthYear: p.birthYear ? String(p.birthYear) : "",
    publicProfile: p.publicProfile,
    variants: (p.nameVariants ?? []).join("\n"),
    biography: toLocalizedValue(p.biography),
    researchInterests: toLocalizedValue(p.researchInterests),
  };
}

export function ProfileTab({ person, requiredLocales }: { person: PersonDetail; requiredLocales: readonly LocaleCode[] }) {
  // Keyed by id only: after a stale_version refetch the typed edits survive and the new version is used.
  return <ProfileForm key={person.id} person={person} requiredLocales={requiredLocales} />;
}

function ProfileForm({ person, requiredLocales }: { person: PersonDetail; requiredLocales: readonly LocaleCode[] }) {
  const t = useTranslations("people");
  const tc = useTranslations("common");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const refresh = useRefreshPerson(person.id);
  const publicId = useId();
  const [error, setError] = useState<string | null>(null);
  const erased = person.status === "ERASED";
  const {
    register,
    control,
    handleSubmit,
    reset,
    setError: setFieldError,
    formState: { errors, isDirty },
  } = useForm<Values, unknown, z.output<typeof schema>>({ resolver: zodResolver(schema), defaultValues: toValues(person) });

  const mutation = useMutation({
    mutationFn: (v: z.output<typeof schema>) =>
      peopleApi.update(person.id, person.version, {
        givenName: v.givenName,
        familyName: v.familyName,
        patronymic: v.patronymic || null,
        manualVariants: v.variants
          .split("\n")
          .map((s) => s.trim())
          .filter(Boolean),
        email: v.email || null,
        gender: v.gender === "unset" ? null : v.gender,
        birthYear: v.birthYear ? Number(v.birthYear) : null,
        biography: orNull(fromLocalizedValue(v.biography)),
        researchInterests: orNull(fromLocalizedValue(v.researchInterests)),
        publicProfile: v.publicProfile,
        // Contact details are edited on their own tab; the profile update must carry them unchanged.
        phone: person.contact?.phone ?? null,
        office: person.contact?.office ?? null,
        website: person.contact?.website ?? null,
        contactPublic: person.contact?.contactPublic ?? false,
      }),
    onSuccess: async (updated) => {
      toast.success(tc("saved"));
      reset(toValues(updated));
      await refresh();
    },
  });

  const onSubmit = handleSubmit(async (v) => {
    setError(null);
    try {
      await mutation.mutateAsync(v);
    } catch (e) {
      setError(problem(e));
      if (isApiError(e) && e.code === "stale_version") await refresh();
      applyServerFieldErrors(e, setFieldError, {
        "person.givenName": "givenName",
        "person.familyName": "familyName",
        "person.patronymic": "patronymic",
        "person.email": "email",
        "person.birthYear": "birthYear",
      });
    }
  });

  const genderOptions: { value: GenderChoice; label: string }[] = [
    { value: "unset", label: tc("notSet") },
    ...GENDERS.map((g) => ({ value: g, label: t(`gender.${g}`) })),
  ];

  return (
    <form onSubmit={onSubmit} noValidate>
      <Card>
        <CardHeader>
          <CardTitle>{t("profileTitle")}</CardTitle>
          <CardDescription>{t("profileDescription")}</CardDescription>
        </CardHeader>
        <CardContent className="flex flex-col gap-6">
          {error ? <Callout variant="danger">{error}</Callout> : null}
          <fieldset disabled={erased} className="grid gap-5 sm:grid-cols-2">
            <FormField label={t("givenName")} error={vm(errors.givenName?.message)} required>
              {(p) => <Input {...p} {...register("givenName")} autoComplete="off" />}
            </FormField>
            <FormField label={t("familyName")} error={vm(errors.familyName?.message)} required>
              {(p) => <Input {...p} {...register("familyName")} autoComplete="off" />}
            </FormField>
            <FormField label={t("patronymic")} hint={t("patronymicHint")} error={vm(errors.patronymic?.message)}>
              {(p) => <Input {...p} {...register("patronymic")} autoComplete="off" />}
            </FormField>
            <FormField label={t("email")} error={vm(errors.email?.message)}>
              {(p) => <Input {...p} {...register("email")} type="email" autoComplete="off" />}
            </FormField>
            <FormField label={t("genderLabel")} hint={t("sensitiveHint")}>
              {(p) => (
                <Controller
                  control={control}
                  name="gender"
                  render={({ field }) => (
                    <Select<GenderChoice> {...p} value={field.value} onValueChange={field.onChange} options={genderOptions} />
                  )}
                />
              )}
            </FormField>
            <FormField label={t("birthYear")} hint={t("sensitiveHint")} error={vm(errors.birthYear?.message)}>
              {(p) => <Input {...p} {...register("birthYear")} inputMode="numeric" maxLength={4} />}
            </FormField>
          </fieldset>

          <div className="flex flex-col gap-2">
            <FormField label={t("nameVariants")} hint={t("nameVariantsHint")}>
              {(p) => <Textarea {...p} {...register("variants")} rows={4} spellCheck={false} disabled={erased} />}
            </FormField>
            {person.nameVariants && person.nameVariants.length > 0 ? (
              <div className="flex flex-wrap gap-1.5" aria-label={t("currentVariants")}>
                {person.nameVariants.map((v) => (
                  <Badge key={v} variant="outline">
                    {v}
                  </Badge>
                ))}
              </div>
            ) : null}
          </div>

          <Controller
            control={control}
            name="biography"
            render={({ field }) => (
              <LocalizedTextInput
                label={t("biography")}
                value={field.value}
                onChange={field.onChange}
                required={[]}
                multiline
                disabled={erased}
                hint={t("contentLocalesHint", { count: requiredLocales.length })}
              />
            )}
          />
          <Controller
            control={control}
            name="researchInterests"
            render={({ field }) => (
              <LocalizedTextInput
                label={t("researchInterests")}
                value={field.value}
                onChange={field.onChange}
                required={[]}
                multiline
                disabled={erased}
              />
            )}
          />
          <div className="flex items-start gap-3">
            <Controller
              control={control}
              name="publicProfile"
              render={({ field }) => (
                <Switch id={publicId} checked={field.value} onCheckedChange={field.onChange} disabled={erased} />
              )}
            />
            <div className="flex flex-col gap-0.5">
              <Label htmlFor={publicId}>{t("publicProfile")}</Label>
              <p className="text-xs text-muted">{t("publicProfileHint")}</p>
            </div>
          </div>
        </CardContent>
        {!erased ? (
          <CardFooter>
            <Button variant="secondary" onClick={() => reset(toValues(person))} disabled={!isDirty}>
              {t("discardChanges")}
            </Button>
            <Button type="submit" loading={mutation.isPending} disabled={!isDirty}>
              {tc("save")}
            </Button>
          </CardFooter>
        ) : null}
      </Card>
    </form>
  );
}
