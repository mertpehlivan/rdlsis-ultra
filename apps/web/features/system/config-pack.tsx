"use client";

import { CheckCircle2, Download, PackageOpen, XCircle } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useRef, useState, type ChangeEvent } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Label } from "@/components/ui/label";
import type { ConfigImportAnalysis, InfraSettings, SettingsPackageApplication } from "@/lib/api/config-types";
import { configApi } from "@/lib/api/endpoints";
import { saveDownloadedFile } from "@/lib/download";
import { useTlsModeLabel } from "./config-shared";
import { ActionError } from "./lock";

const SECRET_KEYS: Record<string, "mailPassword" | "mawApiKey" | "offsiteCredentials"> = {
  "mail.password": "mailPassword",
  "maw.apiKey": "mawApiKey",
  "offsite.credentials": "offsiteCredentials",
};

/** Settings package: download (no secrets) and import → analysis → load into the forms (nothing is saved). */
export function SettingsPackCard({
  onLoad,
}: {
  onLoad: (infrastructure: InfraSettings | null, application: SettingsPackageApplication | null) => void;
}) {
  const t = useTranslations("system.config.pack");
  const tls = useTlsModeLabel();
  const fileId = useId();
  const input = useRef<HTMLInputElement>(null);
  const [exporting, setExporting] = useState(false);
  const [exportError, setExportError] = useState<unknown>(null);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [invalidFile, setInvalidFile] = useState(false);
  const [analysis, setAnalysis] = useState<{ result: ConfigImportAnalysis; secrets: string[] } | null>(null);
  const [loaded, setLoaded] = useState(false);

  const download = async () => {
    setExporting(true);
    setExportError(null);
    try {
      const file = await configApi.exportPack();
      saveDownloadedFile(file, `rdlultra-settings-${new Date().toISOString().slice(0, 10)}.rdlpack`);
    } catch (e) {
      setExportError(e);
    } finally {
      setExporting(false);
    }
  };

  const onFile = async (e: ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    setError(null);
    setInvalidFile(false);
    setAnalysis(null);
    setLoaded(false);
    if (!file) return;
    let parsed: unknown = null;
    try {
      parsed = JSON.parse(await file.text());
    } catch {
      parsed = null;
    }
    if (typeof parsed !== "object" || parsed === null || !("payload" in parsed)) {
      setInvalidFile(true);
      return;
    }
    setPending(true);
    try {
      const result = await configApi.importPack(parsed);
      const excluded = (parsed as { payload?: { secretsExcluded?: unknown } }).payload?.secretsExcluded;
      setAnalysis({ result, secrets: Array.isArray(excluded) ? excluded.map(String) : Object.keys(SECRET_KEYS) });
    } catch (err) {
      setError(err);
    } finally {
      setPending(false);
    }
  };

  const reset = () => {
    setAnalysis(null);
    setLoaded(false);
    if (input.current) input.current.value = "";
  };

  const r = analysis?.result ?? null;
  const usable = r !== null && r.checksumValid && r.formatSupported;
  const infra = r?.infrastructure ?? null;
  const app = r?.application ?? null;
  const appParts = [
    app?.mail?.host ? `SMTP ${app.mail.host}${app.mail.port ? `:${app.mail.port}` : ""}` : null,
    app?.maw?.baseUrl ? `MAW ${app.maw.baseUrl}` : null,
    app?.general?.publicBaseUrl ?? null,
  ].filter(Boolean);

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2">
          <PackageOpen className="size-5 text-accent" aria-hidden="true" />
          {t("title")}
        </CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-5">
        <div className="flex flex-col gap-2">
          <div>
            <Button variant="secondary" size="sm" loading={exporting} onClick={download}>
              <Download aria-hidden="true" />
              {t("export")}
            </Button>
          </div>
          {exportError ? <ActionError error={exportError} /> : null}
        </div>

        <div className="flex flex-col gap-1.5 border-t border-border pt-5">
          <Label htmlFor={fileId}>{t("importLabel")}</Label>
          <input
            ref={input}
            id={fileId}
            type="file"
            accept=".rdlpack,application/json,.json"
            onChange={onFile}
            disabled={pending}
            aria-describedby={`${fileId}-hint`}
            className="block w-full text-sm file:me-3 file:rounded-md file:border file:border-border-strong file:bg-surface file:px-3 file:py-2 file:text-sm file:font-medium file:text-fg hover:file:bg-surface-2"
          />
          <p id={`${fileId}-hint`} className="text-xs leading-5 text-muted">
            {t("importHint")}
          </p>
          {pending ? (
            <p role="status" className="text-sm text-muted">
              {t("analyzing")}
            </p>
          ) : null}
          {invalidFile ? <Callout variant="danger">{t("fileInvalid")}</Callout> : null}
          {error ? <ActionError error={error} /> : null}
        </div>

        {r ? (
          <section aria-labelledby="pack-analysis" className="flex flex-col gap-3 rounded-md border border-border p-4">
            <h3 id="pack-analysis" className="text-sm font-semibold">
              {t("analysisTitle")}
            </h3>
            <ul className="flex flex-col gap-1 text-sm">
              <li className={r.checksumValid ? "inline-flex items-center gap-1.5 text-success" : "inline-flex items-center gap-1.5 text-danger"}>
                {r.checksumValid ? <CheckCircle2 className="size-4" aria-hidden="true" /> : <XCircle className="size-4" aria-hidden="true" />}
                {r.checksumValid ? t("checksumValid") : t("checksumInvalid")}
              </li>
              {!r.formatSupported ? (
                <li className="inline-flex items-center gap-1.5 text-danger">
                  <XCircle className="size-4" aria-hidden="true" />
                  {t("formatUnsupported")}
                </li>
              ) : null}
              <li>
                {infra
                  ? t("infrastructure", {
                      summary: `${infra.site?.domain || "–"} · ${tls(infra.tls?.mode)} · ${infra.backup?.time ?? "–"} UTC`,
                    })
                  : t("noInfrastructure")}
              </li>
              {appParts.length > 0 ? <li className="break-all">{t("application", { summary: appParts.join(" · ") })}</li> : null}
            </ul>
            {r.warnings && r.warnings.length > 0 ? (
              <Callout variant="warning" title={t("warningsTitle")}>
                <ul className="list-disc ps-5">
                  {r.warnings.map((w) => (
                    <li key={w}>{w}</li>
                  ))}
                </ul>
              </Callout>
            ) : null}
            {analysis && analysis.secrets.length > 0 ? (
              <p className="text-xs text-muted">
                {t("secretsExcluded", {
                  list: analysis.secrets.map((s) => (SECRET_KEYS[s] ? t(`secretNames.${SECRET_KEYS[s]}`) : s)).join(", "),
                })}
              </p>
            ) : null}
            {loaded ? (
              <Callout variant="success" role="status">
                {t("loaded")}
              </Callout>
            ) : (
              <div className="flex flex-wrap gap-2">
                <Button
                  size="sm"
                  disabled={!usable}
                  onClick={() => {
                    onLoad(infra, app);
                    setLoaded(true);
                  }}
                >
                  {t("load")}
                </Button>
                <Button size="sm" variant="ghost" onClick={reset}>
                  {t("discard")}
                </Button>
              </div>
            )}
          </section>
        ) : null}
      </CardContent>
    </Card>
  );
}
