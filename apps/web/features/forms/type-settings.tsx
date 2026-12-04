"use client";

import { useQueryClient } from "@tanstack/react-query";
import { X } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState, type FormEvent } from "react";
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
import { RefSelect, useRefLabel } from "@/features/reference/ref-options";
import { isApiError } from "@/lib/api/errors";
import { formsAdminApi } from "@/lib/api/endpoints";
import type { LocaleCode, RecordTypeInput, RecordTypeView, RegionProfile } from "@/lib/api/types";
import { fromLocalizedValue, toLocalizedValue } from "@/lib/localized";
import { useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { TYPES_KEY } from "./types-query";

type RegionChoice = RegionProfile | "ALL";

function mappingText(value: Record<string, unknown> | null | undefined): string {
  return value && Object.keys(value).length > 0 ? JSON.stringify(value, null, 2) : "";
}

/** Parses the YÖKSİS mapping editor: empty = {}, otherwise a JSON object (null when invalid). */
function parseMapping(text: string): Record<string, unknown> | null {
  if (!text.trim()) return {};
  try {
    const parsed: unknown = JSON.parse(text);
    return parsed && typeof parsed === "object" && !Array.isArray(parsed) ? (parsed as Record<string, unknown>) : null;
  } catch {
    return null;
  }
}

/**
 * Name, group, order, activity, region, the YÖKSİS export mapping and (publication kinds) the
 * source-type mapping of a record type. The API keeps stored values for settings sent as null,
 * so a field this client does not know (older API without the view fields) is simply omitted.
 */
export function TypeSettings({ type, requiredLocales }: { type: RecordTypeView; requiredLocales: readonly LocaleCode[] }) {
  const t = useTranslations("forms");
  const tc = useTranslations("common");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const pubLabel = useRefLabel("publication_type");
  const ids = useId();
  const mappingKnown = type.sourceMapping !== undefined;
  const yoksisKnown = type.yoksisMapping !== undefined;
  const regionKnown = type.region !== undefined;
  const [name, setName] = useState(toLocalizedValue(type.name));
  const [description, setDescription] = useState(toLocalizedValue(type.description));
  const [group, setGroup] = useState(type.groupCode);
  const [sort, setSort] = useState(String(type.sortOrder));
  const [active, setActive] = useState(type.active);
  const [region, setRegion] = useState<RegionChoice>(type.region ?? "ALL");
  const [yoksis, setYoksis] = useState(mappingText(type.yoksisMapping));
  const [editMapping, setEditMapping] = useState(mappingKnown);
  const [pubTypes, setPubTypes] = useState<string[]>(type.sourceMapping?.publicationTypes ?? []);
  const [fallback, setFallback] = useState(type.sourceMapping?.fallback === true);
  const [touched, setTouched] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const missing = requiredLocales.filter((l) => !name[l].trim());
  const groupOk = /^[a-z][a-z0-9_]{1,63}$/.test(group);
  const yoksisValue = parseMapping(yoksis);
  const yoksisChanged = yoksis.trim() !== mappingText(type.yoksisMapping).trim();
  const yoksisOk = !yoksisChanged || yoksisValue !== null;

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setTouched(true);
    if (missing.length || !groupOk || !yoksisOk) return;
    setPending(true);
    setError(null);
    const desc = fromLocalizedValue(description);
    const body: RecordTypeInput = {
      groupCode: group,
      name: fromLocalizedValue(name),
      description: desc.tr || desc.en || desc.az ? desc : null,
      sortOrder: Number(sort) || 0,
      active,
      cardTemplate: type.cardTemplate,
      // null keeps the stored value on the server; only changed settings are sent.
      region: region === "ALL" ? null : region,
      yoksisMapping: yoksisChanged ? yoksisValue : null,
      sourceMapping: editMapping ? { ...(type.sourceMapping ?? {}), publicationTypes: pubTypes, fallback } : null,
    };
    try {
      await formsAdminApi.updateType(type.code, type.version, body);
      toast.success(t("typeSaved"));
      await queryClient.invalidateQueries({ queryKey: TYPES_KEY });
    } catch (err) {
      setError(problem(err));
      if (isApiError(err) && err.code === "stale_version") void queryClient.invalidateQueries({ queryKey: TYPES_KEY });
    } finally {
      setPending(false);
    }
  };

  return (
    <form onSubmit={submit} noValidate>
      <Card>
        <CardHeader>
          <CardTitle>{t("settingsTitle")}</CardTitle>
          <CardDescription>{t("settingsDescription")}</CardDescription>
        </CardHeader>
        <CardContent className="flex flex-col gap-5">
          {error ? <Callout variant="danger">{error}</Callout> : null}
          <LocalizedTextInput
            label={t("typeName")}
            value={name}
            onChange={setName}
            required={requiredLocales}
            error={touched && missing.length ? vm("missingTranslations") : undefined}
            maxLength={200}
          />
          <LocalizedTextInput label={t("typeDescription")} value={description} onChange={setDescription} required={[]} multiline />
          <div className="grid gap-5 sm:grid-cols-2 lg:grid-cols-4">
            <FormField label={t("groupLabel")} hint={t("groupCodeHint")} error={touched && !groupOk ? vm("invalid") : undefined} required>
              {(p) => <Input {...p} value={group} onChange={(e) => setGroup(e.target.value.toLowerCase())} className="font-mono" />}
            </FormField>
            <FormField label={t("sortOrder")}>
              {(p) => <Input {...p} value={sort} inputMode="numeric" onChange={(e) => setSort(e.target.value)} />}
            </FormField>
            <FormField label={t("typeRegion")} hint={regionKnown ? t("typeRegionHint") : undefined}>
              {(p) => (
                <Select<RegionChoice>
                  {...p}
                  value={region}
                  onValueChange={setRegion}
                  options={[
                    { value: "ALL", label: t("regionAll") },
                    { value: "TR", label: t("regionTR") },
                    { value: "AZ", label: t("regionAZ") },
                  ]}
                />
              )}
            </FormField>
            <div className="flex items-end gap-3 pb-2">
              <Switch id={`${ids}-active`} checked={active} onCheckedChange={setActive} />
              <Label htmlFor={`${ids}-active`}>{t("typeActive")}</Label>
            </div>
          </div>
          {!active ? <Callout variant="warning">{t("inactiveHint")}</Callout> : null}

          {type.coreKind === "PUBLICATION" ? (
            <section className="flex flex-col gap-3 rounded-md border border-border p-4" aria-labelledby={`${ids}-map`}>
              <div className="flex flex-col gap-1">
                <h3 id={`${ids}-map`} className="text-sm font-semibold">
                  {t("sourceMappingTitle")}
                </h3>
                <p className="text-sm text-muted">{t("sourceMappingBody")}</p>
              </div>
              {mappingKnown ? null : (
                <div className="flex items-center gap-3">
                  <Switch id={`${ids}-edit`} checked={editMapping} onCheckedChange={setEditMapping} />
                  <Label htmlFor={`${ids}-edit`}>{t("sourceMappingReplace")}</Label>
                </div>
              )}
              {editMapping ? (
                <>
                  {mappingKnown ? null : <Callout variant="warning">{t("sourceMappingWarning")}</Callout>}
                  {pubTypes.length > 0 ? (
                    <ul className="flex flex-wrap gap-1.5">
                      {pubTypes.map((code) => (
                        <li key={code}>
                          <Badge variant="accent" className="py-1 pe-1">
                            {pubLabel(code)}
                            <button
                              type="button"
                              className="inline-flex size-4 items-center justify-center rounded-full hover:bg-accent/15"
                              aria-label={t("removeMapping", { value: pubLabel(code) })}
                              onClick={() => setPubTypes((x) => x.filter((c) => c !== code))}
                            >
                              <X aria-hidden="true" />
                            </button>
                          </Badge>
                        </li>
                      ))}
                    </ul>
                  ) : (
                    <p className="text-sm text-muted">{t("sourceMappingEmpty")}</p>
                  )}
                  <FormField label={t("sourceMappingTypes")}>
                    {(p) => (
                      <RefSelect
                        {...p}
                        list="publication_type"
                        value={null}
                        exclude={pubTypes}
                        onChange={(v) => v && setPubTypes((x) => [...x, v])}
                      />
                    )}
                  </FormField>
                  <div className="flex items-center gap-3">
                    <Switch id={`${ids}-fb`} checked={fallback} onCheckedChange={setFallback} />
                    <Label htmlFor={`${ids}-fb`}>{t("sourceMappingFallback")}</Label>
                  </div>
                </>
              ) : null}
            </section>
          ) : null}

          <section className="flex flex-col gap-3 rounded-md border border-border p-4" aria-labelledby={`${ids}-yoksis`}>
            <div className="flex flex-col gap-1">
              <h3 id={`${ids}-yoksis`} className="text-sm font-semibold">
                {t("yoksisMappingTitle")}
              </h3>
              <p className="text-sm text-muted">{t("yoksisMappingBody")}</p>
            </div>
            {yoksisKnown ? null : <Callout variant="warning">{t("yoksisMappingUnknown")}</Callout>}
            <FormField
              label={t("yoksisMappingLabel")}
              hint={t("yoksisMappingHint")}
              error={touched && !yoksisOk ? t("yoksisMappingInvalid") : undefined}
            >
              {(p) => (
                <Textarea
                  {...p}
                  value={yoksis}
                  onChange={(e) => setYoksis(e.target.value)}
                  rows={6}
                  spellCheck={false}
                  className="font-mono text-xs"
                />
              )}
            </FormField>
          </section>
        </CardContent>
        <CardFooter>
          <Button type="submit" loading={pending}>
            {tc("save")}
          </Button>
        </CardFooter>
      </Card>
    </form>
  );
}
