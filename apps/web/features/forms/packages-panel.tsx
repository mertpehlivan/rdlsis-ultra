"use client";

import { useQueryClient } from "@tanstack/react-query";
import { CheckCircle2, Download, FileUp, PackageOpen, RotateCcw } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useRef, useState, type ChangeEvent } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Checkbox } from "@/components/ui/checkbox";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { toast } from "@/components/ui/toast";
import { formsAdminApi } from "@/lib/api/endpoints";
import type { FormPack, ImportResult, ListDecision, PackAnalysis, PackTypeState, TypeDecision } from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { useProblemMessage } from "@/lib/use-messages";
import { todayIso } from "@/lib/utils";
import { TYPES_KEY, useRecordTypes } from "./types-query";

const STATE_VARIANT: Record<PackTypeState, "success" | "accent" | "warning" | "danger"> = {
  NEW: "accent",
  SAME: "success",
  DIFFERENT: "warning",
  CORE_KIND_CONFLICT: "danger",
};

function isPack(value: unknown): value is FormPack {
  if (!value || typeof value !== "object") return false;
  const v = value as Record<string, unknown>;
  const payload = v.payload as Record<string, unknown> | undefined;
  return typeof v.checksum === "string" && !!payload && Array.isArray(payload.recordTypes) && Array.isArray(payload.referenceLists);
}

export function PackagesPanel() {
  return (
    <div className="grid gap-6 lg:grid-cols-2">
      <ExportCard />
      <ImportCard />
    </div>
  );
}

function ExportCard() {
  const t = useTranslations("forms");
  const locale = useLocale();
  const problem = useProblemMessage();
  const types = useRecordTypes();
  const allId = useId();
  const published = (types.data ?? []).filter((x) => x.publishedVersion);
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [pending, setPending] = useState(false);
  const allState: boolean | "indeterminate" =
    selected.size === 0 ? false : selected.size === published.length ? true : "indeterminate";

  const download = async () => {
    setPending(true);
    try {
      const pack = await formsAdminApi.exportPack([...selected]);
      const blob = new Blob([JSON.stringify(pack, null, 2)], { type: "application/json" });
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = `rdl-forms-${todayIso()}.rdlpack`;
      document.body.appendChild(a);
      a.click();
      a.remove();
      URL.revokeObjectURL(url);
      toast.success(t("exportDone", { count: pack.payload.recordTypes.length }));
    } catch (e) {
      toast.error(problem(e));
    } finally {
      setPending(false);
    }
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("exportTitle")}</CardTitle>
        <CardDescription>{t("exportDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4">
        {published.length === 0 ? (
          <p className="text-sm text-muted">{t("exportNothing")}</p>
        ) : (
          <>
            <div className="flex items-center gap-2 border-b border-border pb-2">
              <Checkbox
                id={allId}
                checked={allState}
                onCheckedChange={(v) => setSelected(v === true ? new Set(published.map((x) => x.code)) : new Set())}
              />
              <Label htmlFor={allId}>{t("exportAll", { count: published.length })}</Label>
            </div>
            <ul className="flex max-h-72 flex-col gap-1.5 overflow-y-auto">
              {published.map((type) => (
                <li key={type.code} className="flex items-center gap-2">
                  <Checkbox
                    id={`exp-${type.code}`}
                    checked={selected.has(type.code)}
                    onCheckedChange={(v) =>
                      setSelected((s) => {
                        const next = new Set(s);
                        if (v === true) next.add(type.code);
                        else next.delete(type.code);
                        return next;
                      })
                    }
                  />
                  <Label htmlFor={`exp-${type.code}`} className="font-normal">
                    {resolveText(type.name, locale) || type.code}{" "}
                    <code className="font-mono text-xs text-muted">{type.code}</code>
                  </Label>
                </li>
              ))}
            </ul>
            <p className="text-xs text-muted">{selected.size === 0 ? t("exportHintAll") : t("exportHintSelected", { count: selected.size })}</p>
          </>
        )}
        <div>
          <Button onClick={download} loading={pending} disabled={published.length === 0}>
            <Download aria-hidden="true" />
            {t("exportAction")}
          </Button>
        </div>
      </CardContent>
    </Card>
  );
}

type Step = { kind: "upload" } | { kind: "decide"; pack: FormPack; analysis: PackAnalysis } | { kind: "done"; result: ImportResult };

function ImportCard() {
  const t = useTranslations("forms");
  const ts = useTranslations("forms.packState");
  const locale = useLocale();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const fileId = useId();
  const input = useRef<HTMLInputElement>(null);
  const [step, setStep] = useState<Step>({ kind: "upload" });
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const [typeDecisions, setTypeDecisions] = useState<Record<string, TypeDecision>>({});
  const [listDecisions, setListDecisions] = useState<Record<string, ListDecision>>({});

  const reset = () => {
    setStep({ kind: "upload" });
    setError(null);
    if (input.current) input.current.value = "";
  };

  const onFile = async (e: ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    setError(null);
    setPending(true);
    try {
      let parsed: unknown;
      try {
        parsed = JSON.parse(await file.text());
      } catch {
        parsed = null;
      }
      if (!isPack(parsed)) {
        setError(t("packInvalid"));
        return;
      }
      const analysis = await formsAdminApi.analyze(parsed);
      setTypeDecisions(
        Object.fromEntries(
          analysis.types.map((x) => [x.code, x.state === "NEW" || x.state === "DIFFERENT" ? "IMPORT_AS_DRAFT" : "SKIP"]),
        ),
      );
      setListDecisions(Object.fromEntries(analysis.lists.map((l) => [l.code, "ADD_MISSING"])));
      setStep({ kind: "decide", pack: parsed, analysis });
    } catch (err) {
      setError(problem(err));
    } finally {
      setPending(false);
    }
  };

  const apply = async () => {
    if (step.kind !== "decide") return;
    setPending(true);
    setError(null);
    try {
      const result = await formsAdminApi.apply(step.pack, typeDecisions, listDecisions);
      setStep({ kind: "done", result });
      toast.success(t("importDone"));
      await queryClient.invalidateQueries({ queryKey: TYPES_KEY });
      void queryClient.invalidateQueries({ queryKey: ["ref"] });
    } catch (err) {
      setError(problem(err));
    } finally {
      setPending(false);
    }
  };

  const typeName = (code: string) => {
    if (step.kind !== "decide") return code;
    const pt = step.pack.payload.recordTypes.find((x) => x.code === code);
    return pt ? resolveText(pt.name, locale) || code : code;
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("importTitle")}</CardTitle>
        <CardDescription>{t("importDescription")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4">
        <ol className="flex gap-2 text-xs" aria-label={t("importSteps")}>
          {(["upload", "decide", "done"] as const).map((s, i) => (
            <li
              key={s}
              aria-current={step.kind === s ? "step" : undefined}
              className={
                step.kind === s
                  ? "rounded-full border border-accent bg-accent-soft px-2.5 py-1 font-medium text-accent"
                  : "rounded-full border border-border px-2.5 py-1 text-muted"
              }
            >
              {t(`importStep.${s}`, { n: i + 1 })}
            </li>
          ))}
        </ol>
        {error ? <Callout variant="danger">{error}</Callout> : null}

        {step.kind === "upload" ? (
          <div className="flex flex-col gap-2">
            <Label htmlFor={fileId}>{t("packFile")}</Label>
            <input
              ref={input}
              id={fileId}
              type="file"
              accept=".rdlpack,application/json,.json"
              onChange={onFile}
              disabled={pending}
              className="block w-full text-sm file:me-3 file:rounded-md file:border file:border-border-strong file:bg-surface file:px-3 file:py-2 file:text-sm file:font-medium file:text-fg hover:file:bg-surface-2"
            />
            <p className="text-xs text-muted">{t("packFileHint")}</p>
            {pending ? <p className="text-sm text-muted">{t("analyzing")}</p> : null}
          </div>
        ) : null}

        {step.kind === "decide" ? (
          <div className="flex flex-col gap-5">
            {!step.analysis.checksumValid ? <Callout variant="danger">{t("checksumBad")}</Callout> : null}
            {!step.analysis.formatSupported ? <Callout variant="danger">{t("formatBad")}</Callout> : null}
            <p className="text-sm text-muted">
              {t("packSource", {
                source: step.pack.payload.sourceInstitution ?? "—",
                types: step.pack.payload.recordTypes.length,
                lists: step.pack.payload.referenceLists.length,
              })}
            </p>
            <section className="flex flex-col gap-2" aria-labelledby={`${fileId}-types`}>
              <h3 id={`${fileId}-types`} className="text-sm font-semibold">
                {t("packTypes")}
              </h3>
              <ul className="flex flex-col divide-y divide-border rounded-md border border-border">
                {step.analysis.types.map((x) => (
                  <li key={x.code} className="flex flex-col gap-2 p-3 sm:flex-row sm:items-center sm:justify-between">
                    <div className="flex min-w-0 flex-col">
                      <span className="text-sm font-medium">{typeName(x.code)}</span>
                      <span className="flex flex-wrap items-center gap-1.5 text-xs text-muted">
                        <code className="font-mono">{x.code}</code>
                        <Badge variant={STATE_VARIANT[x.state]}>{ts(x.state)}</Badge>
                        <span>{t("incomingVersion", { version: x.incomingVersion })}</span>
                      </span>
                    </div>
                    <Select<TypeDecision>
                      aria-label={t("decisionFor", { code: x.code })}
                      className="sm:w-52"
                      value={typeDecisions[x.code] ?? "SKIP"}
                      disabled={x.state === "CORE_KIND_CONFLICT"}
                      onValueChange={(v) => setTypeDecisions((d) => ({ ...d, [x.code]: v }))}
                      options={[
                        { value: "SKIP", label: t("decision.SKIP") },
                        { value: "IMPORT_AS_DRAFT", label: t("decision.IMPORT_AS_DRAFT") },
                      ]}
                    />
                  </li>
                ))}
              </ul>
            </section>
            {step.analysis.lists.length > 0 ? (
              <section className="flex flex-col gap-2" aria-labelledby={`${fileId}-lists`}>
                <h3 id={`${fileId}-lists`} className="text-sm font-semibold">
                  {t("packLists")}
                </h3>
                <ul className="flex flex-col divide-y divide-border rounded-md border border-border">
                  {step.analysis.lists.map((l) => (
                    <li key={l.code} className="flex flex-col gap-2 p-3 sm:flex-row sm:items-center sm:justify-between">
                      <div className="flex flex-col">
                        <code className="font-mono text-sm">{l.code}</code>
                        <span className="text-xs text-muted">
                          {l.listExists ? t("listExists") : t("listNew")}
                          {" · "}
                          {t("listChanges", { added: l.newItems, changed: l.changedLabels })}
                        </span>
                      </div>
                      <Select<ListDecision>
                        aria-label={t("decisionFor", { code: l.code })}
                        className="sm:w-60"
                        value={listDecisions[l.code] ?? "ADD_MISSING"}
                        onValueChange={(v) => setListDecisions((d) => ({ ...d, [l.code]: v }))}
                        options={[
                          { value: "SKIP", label: t("listDecision.SKIP") },
                          { value: "ADD_MISSING", label: t("listDecision.ADD_MISSING") },
                          { value: "ADD_AND_UPDATE_LABELS", label: t("listDecision.ADD_AND_UPDATE_LABELS") },
                        ]}
                      />
                    </li>
                  ))}
                </ul>
              </section>
            ) : null}
            <Callout variant="info">{t("importDraftNote")}</Callout>
            <div className="flex flex-col-reverse gap-2 sm:flex-row sm:justify-end">
              <Button variant="secondary" onClick={reset}>
                {t("importRestart")}
              </Button>
              <Button onClick={apply} loading={pending} disabled={!step.analysis.checksumValid || !step.analysis.formatSupported}>
                <PackageOpen aria-hidden="true" />
                {t("importApply")}
              </Button>
            </div>
          </div>
        ) : null}

        {step.kind === "done" ? (
          <div className="flex flex-col gap-4">
            <Callout variant="success" title={t("importDone")}>
              <span className="flex items-center gap-2">
                <CheckCircle2 className="size-4 text-success" aria-hidden="true" />
                {t("importResult", { types: step.result.importedTypesAsDrafts, lists: step.result.referenceListsTouched })}
              </span>
            </Callout>
            <div>
              <Button variant="secondary" onClick={reset}>
                <RotateCcw aria-hidden="true" />
                {t("importAnother")}
              </Button>
            </div>
          </div>
        ) : null}
        {step.kind === "upload" && !pending ? (
          <p className="flex items-center gap-2 text-xs text-muted">
            <FileUp className="size-3.5" aria-hidden="true" />
            {t("importPrivacy")}
          </p>
        ) : null}
      </CardContent>
    </Card>
  );
}
