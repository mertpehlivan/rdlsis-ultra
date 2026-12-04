"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { CircleCheck, Eye, FileCheck2, RotateCcw, Save, Send } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useMemo, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Skeleton } from "@/components/ui/skeleton";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { toast } from "@/components/ui/toast";
import { DynamicForm, validateData, type ErrorMap, type FormData } from "@/features/records/dynamic-form";
import { isApiError } from "@/lib/api/errors";
import { formsAdminApi } from "@/lib/api/endpoints";
import type { CheckResult, FormDefinition, FormSchema, LocaleCode, SchemaProblem, TransformOp } from "@/lib/api/types";
import { useProblemMessage } from "@/lib/use-messages";
import { useSchemaProblemText } from "../labels";
import { TYPES_KEY } from "../types-query";
import { CheckPanel } from "./check-panel";
import { FieldListEditor } from "./field-list-editor";
import { normalizeSchema } from "./schema-utils";
import { SectionsEditor } from "./sections-editor";
import { TransformsEditor } from "./transforms-editor";

export const draftKey = (code: string) => ["admin", "forms", code, "draft"] as const;
export const versionsKey = (code: string) => ["admin", "forms", code, "versions"] as const;

export function FormBuilder({ code, requiredLocales }: { code: string; requiredLocales: readonly LocaleCode[] }) {
  const problem = useProblemMessage();
  const draft = useQuery({ queryKey: draftKey(code), queryFn: () => formsAdminApi.draft(code) });
  if (draft.isPending) {
    return (
      <div className="grid gap-4 xl:grid-cols-2" aria-busy="true">
        <Skeleton className="h-96" />
        <Skeleton className="h-96" />
      </div>
    );
  }
  if (draft.isError) return <Callout variant="danger">{problem(draft.error)}</Callout>;
  // Re-mounted per draft id so a rollback or publish starts from the server's state.
  return <BuilderBody key={draft.data.id} code={code} initial={draft.data} requiredLocales={requiredLocales} />;
}

function asCheck(error: unknown): CheckResult | null {
  if (!isApiError(error) || error.code !== "publish_blocked") return null;
  const list = (v: unknown): SchemaProblem[] => (Array.isArray(v) ? (v as SchemaProblem[]) : []);
  return { schemaErrors: list(error.body.schemaErrors), compatibilityProblems: list(error.body.compatibilityProblems), recordsToMigrate: 0 };
}

function BuilderBody({ code, initial, requiredLocales }: { code: string; initial: FormDefinition; requiredLocales: readonly LocaleCode[] }) {
  const t = useTranslations("formBuilder");
  const problem = useProblemMessage();
  const problemText = useSchemaProblemText();
  const queryClient = useQueryClient();
  const noteId = useId();
  const [schema, setSchema] = useState<FormSchema>(() => normalizeSchema(initial.schema));
  const [ops, setOps] = useState<TransformOp[]>(initial.transforms ?? []);
  const [note, setNote] = useState(initial.changeNote ?? "");
  const [version, setVersion] = useState(initial.version);
  const [dirty, setDirty] = useState(false);
  const [busy, setBusy] = useState<"save" | "check" | "publish" | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [check, setCheck] = useState<{ result: CheckResult; blocked: boolean } | null>(null);
  const [publishOpen, setPublishOpen] = useState(false);
  const [tab, setTab] = useState("fields");
  const [preview, setPreview] = useState<FormData>({});
  const [previewErrors, setPreviewErrors] = useState<ErrorMap>({});

  const versions = useQuery({ queryKey: versionsKey(code), queryFn: () => formsAdminApi.versions(code) });
  const published = versions.data?.find((v) => v.status === "PUBLISHED") ?? null;

  const edit = <T,>(setter: (v: T) => void) => (v: T) => {
    setter(v);
    setDirty(true);
    setCheck(null);
  };

  const rowProblems = useMemo(() => {
    const out: Record<string, string[]> = {};
    if (!check) return out;
    for (const p of [...check.result.schemaErrors, ...check.result.compatibilityProblems]) {
      const key = p.path.split(/[.[]/)[0];
      (out[key] ??= []).push(problemText(p.code));
    }
    return out;
  }, [check, problemText]);

  const save = async (quiet = false): Promise<boolean> => {
    setError(null);
    try {
      const saved = await formsAdminApi.saveDraft(code, { version, schema, transforms: ops, changeNote: note.trim() || null });
      setVersion(saved.version);
      setDirty(false);
      queryClient.setQueryData(draftKey(code), saved);
      if (!quiet) toast.success(t("draftSaved"));
      return true;
    } catch (e) {
      setError(problem(e));
      return false;
    }
  };

  const run = async (kind: "save" | "check" | "publish") => {
    setBusy(kind);
    try {
      if (kind === "save") {
        await save();
        return;
      }
      if (dirty && !(await save(true))) return;
      if (kind === "check") {
        setCheck({ result: await formsAdminApi.check(code), blocked: false });
        return;
      }
      try {
        const done = await formsAdminApi.publish(code);
        toast.success(t("published", { version: done.schemaVersion }));
        setCheck(null);
        await Promise.all([
          queryClient.invalidateQueries({ queryKey: TYPES_KEY }),
          queryClient.invalidateQueries({ queryKey: versionsKey(code) }),
          queryClient.invalidateQueries({ queryKey: ["forms", "published", code] }),
        ]);
        await queryClient.invalidateQueries({ queryKey: draftKey(code) });
      } catch (e) {
        const blocked = asCheck(e);
        if (blocked) setCheck({ result: blocked, blocked: true });
        else setError(problem(e));
      }
    } catch (e) {
      setError(problem(e));
    } finally {
      setBusy(null);
    }
  };

  const draftKeys = schema.fields.map((f) => f.key);
  const publishedKeys = (published?.schema.fields ?? []).map((f) => f.key);

  return (
    <div className="flex flex-col gap-5">
      <section
        aria-label={t("toolbar")}
        className="flex flex-col gap-4 rounded-lg border border-border bg-surface p-4 shadow-card lg:flex-row lg:items-end lg:justify-between"
      >
        <div className="flex flex-1 flex-col gap-3 sm:flex-row sm:items-end">
          <div className="flex flex-wrap items-center gap-2">
            <Badge variant="accent">{t("draftVersion", { version: initial.schemaVersion })}</Badge>
            {published ? <Badge variant="success">{t("liveVersion", { version: published.schemaVersion })}</Badge> : <Badge variant="warning">{t("neverPublished")}</Badge>}
            {dirty ? <Badge variant="warning">{t("unsaved")}</Badge> : <Badge variant="outline">{t("saved")}</Badge>}
          </div>
          <div className="flex min-w-0 flex-1 flex-col gap-1.5 sm:max-w-md">
            <Label htmlFor={noteId}>{t("changeNote")}</Label>
            <Input id={noteId} value={note} maxLength={500} placeholder={t("changeNotePlaceholder")} onChange={(e) => edit(setNote)(e.target.value)} />
          </div>
        </div>
        <div className="flex flex-wrap gap-2">
          <Button variant="secondary" onClick={() => run("save")} loading={busy === "save"} disabled={!dirty || busy !== null}>
            <Save aria-hidden="true" />
            {t("saveDraft")}
          </Button>
          <Button variant="secondary" onClick={() => run("check")} loading={busy === "check"} disabled={busy !== null}>
            <FileCheck2 aria-hidden="true" />
            {t("check")}
          </Button>
          <Button onClick={() => setPublishOpen(true)} loading={busy === "publish"} disabled={busy !== null}>
            <Send aria-hidden="true" />
            {t("publish")}
          </Button>
        </div>
      </section>

      {error ? (
        <Callout
          variant="danger"
          action={
            <Button variant="secondary" size="sm" onClick={() => queryClient.invalidateQueries({ queryKey: draftKey(code) })}>
              <RotateCcw aria-hidden="true" />
              {t("reloadDraft")}
            </Button>
          }
        >
          {error}
        </Callout>
      ) : null}
      {check ? <CheckPanel result={check.result} blocked={check.blocked} /> : null}

      <div className="grid grid-cols-[minmax(0,1fr)] gap-5 xl:grid-cols-[minmax(0,1fr)_minmax(0,1fr)]">
        <Card>
          <CardHeader>
            <CardTitle>{t("editorTitle")}</CardTitle>
          </CardHeader>
          <CardContent>
            <Tabs value={tab} onValueChange={setTab}>
              <TabsList aria-label={t("editorTitle")}>
                <TabsTrigger value="fields">{t("tabFields", { count: schema.fields.length })}</TabsTrigger>
                <TabsTrigger value="sections">{t("tabSections", { count: schema.sections.length })}</TabsTrigger>
                <TabsTrigger value="transforms">{t("tabTransforms", { count: ops.length })}</TabsTrigger>
              </TabsList>
              <TabsContent value="fields" className="mt-4">
                <FieldListEditor
                  fields={schema.fields}
                  onChange={edit((fields) => setSchema((s) => ({ ...s, fields })))}
                  requiredLocales={requiredLocales}
                  problems={rowProblems}
                />
              </TabsContent>
              <TabsContent value="sections" className="mt-4">
                <SectionsEditor
                  sections={schema.sections}
                  fields={schema.fields}
                  onChange={edit((sections) => setSchema((s) => ({ ...s, sections })))}
                  requiredLocales={requiredLocales}
                />
              </TabsContent>
              <TabsContent value="transforms" className="mt-4">
                <TransformsEditor ops={ops} onChange={edit(setOps)} publishedKeys={publishedKeys} draftKeys={draftKeys} />
              </TabsContent>
            </Tabs>
          </CardContent>
        </Card>

        <Card className="xl:sticky xl:top-20 xl:max-h-[calc(100dvh-6rem)] xl:overflow-y-auto">
          <CardHeader className="sm:flex-row sm:items-center sm:justify-between">
            <CardTitle className="flex items-center gap-2">
              <Eye className="size-4 text-muted" aria-hidden="true" />
              {t("previewTitle")}
            </CardTitle>
            <div className="flex gap-2">
              <Button variant="ghost" size="sm" onClick={() => setPreviewErrors(validateData(schema.fields, preview))}>
                <CircleCheck aria-hidden="true" />
                {t("previewValidate")}
              </Button>
              <Button
                variant="ghost"
                size="sm"
                onClick={() => {
                  setPreview({});
                  setPreviewErrors({});
                }}
              >
                {t("previewClear")}
              </Button>
            </div>
          </CardHeader>
          <CardContent className="flex flex-col gap-4">
            <p className="text-xs text-muted">{t("previewHint")}</p>
            <DynamicForm schema={schema} value={preview} onChange={setPreview} errors={previewErrors} />
          </CardContent>
        </Card>
      </div>

      <ConfirmDialog
        open={publishOpen}
        onOpenChange={setPublishOpen}
        title={t("publishTitle")}
        description={t("publishDescription", { version: initial.schemaVersion })}
        confirmLabel={t("publish")}
        onConfirm={async () => {
          setPublishOpen(false);
          await run("publish");
        }}
      />
    </div>
  );
}
