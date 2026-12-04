"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ArrowLeft, ExternalLink, Eye, Trash2 } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useState, type FormEvent } from "react";
import { Markdown } from "@/components/public/markdown";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card";
import { FormField } from "@/components/ui/form-field";
import { Input, Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { Switch } from "@/components/ui/switch";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { toast } from "@/components/ui/toast";
import { Link, useRouter } from "@/i18n/navigation";
import { refreshPublicData } from "@/lib/actions";
import { isApiError } from "@/lib/api/errors";
import { publicSiteAdminApi } from "@/lib/api/endpoints";
import { LOCALE_CODES, type LocaleCode } from "@/lib/api/types";
import { fromLocalizedValue, toLocalizedValue } from "@/lib/localized";
import { CMS_KINDS, type CmsKind, type CmsPage, type CmsPageInput } from "@/lib/public/types";
import { useProblemMessage } from "@/lib/use-messages";
import { CMS_PAGES_KEY, KIND_KEYS, fromLocalInput, pageState, toLocalInput } from "./cms-shared";

const SLUG = /^[a-z0-9]+(?:-[a-z0-9]+)*$/;

export interface CmsEditorProps {
  /** "new" or the page id. */
  id: string;
  initialKind?: CmsKind;
  requiredLocales: readonly LocaleCode[];
}

/** Loads the page (the admin API lists all pages; there is no single-page read) and opens the form. */
export function CmsEditor({ id, initialKind, requiredLocales }: CmsEditorProps) {
  const t = useTranslations("publicsite");
  const problem = useProblemMessage();
  const isNew = id === "new";
  const pages = useQuery({ queryKey: CMS_PAGES_KEY, queryFn: publicSiteAdminApi.pages, enabled: !isNew });
  if (isNew) return <CmsForm page={null} initialKind={initialKind ?? "PAGE"} requiredLocales={requiredLocales} />;
  if (pages.isPending) return <Skeleton className="h-96" />;
  if (pages.isError) return <Callout variant="danger">{problem(pages.error)}</Callout>;
  const page = pages.data.find((p) => p.id === id);
  if (!page) return <Callout variant="warning">{t("pageMissing")}</Callout>;
  // Remount on version change so a saved (or concurrently updated) page reloads its fields.
  return <CmsForm key={`${page.id}-${page.version}`} page={page} initialKind={page.kind} requiredLocales={requiredLocales} />;
}

function CmsForm({ page, initialKind, requiredLocales }: { page: CmsPage | null; initialKind: CmsKind; requiredLocales: readonly LocaleCode[] }) {
  const t = useTranslations("publicsite");
  const tl = useTranslations("locale");
  const tc = useTranslations("common");
  const locale = useLocale();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const router = useRouter();
  const ids = useId();
  const [kind, setKind] = useState<CmsKind>(initialKind);
  const [slug, setSlug] = useState(page?.slug ?? "");
  const [sortOrder, setSortOrder] = useState(String(page?.sortOrder ?? 0));
  const [published, setPublished] = useState(page?.published ?? false);
  const [from, setFrom] = useState(toLocalInput(page?.publishFrom));
  const [to, setTo] = useState(toLocalInput(page?.publishTo));
  const [title, setTitle] = useState(toLocalizedValue(page?.title));
  const [body, setBody] = useState(toLocalizedValue(page?.body));
  const [tab, setTab] = useState<LocaleCode>(requiredLocales[0] ?? "tr");
  const [preview, setPreview] = useState(false);
  const [touched, setTouched] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [confirmDelete, setConfirmDelete] = useState(false);

  const missing = requiredLocales.filter((l) => !title[l].trim());
  const slugOk = !slug.trim() || SLUG.test(slug.trim());
  const fromIso = fromLocalInput(from);
  const toIso = fromLocalInput(to);
  const windowOk = !fromIso || !toIso || Date.parse(toIso) > Date.parse(fromIso);
  const orderOk = /^-?\d{1,6}$/.test(sortOrder.trim());
  const state = pageState({ published, publishFrom: fromIso, publishTo: toIso });

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setTouched(true);
    if (missing.length || !slugOk || !windowOk || !orderOk) {
      setError(t("fixErrors"));
      return;
    }
    setPending(true);
    setError(null);
    const bodyValue = fromLocalizedValue(body);
    const input: CmsPageInput = {
      slug: slug.trim() || null,
      kind,
      title: fromLocalizedValue(title),
      body: bodyValue.tr || bodyValue.en || bodyValue.az ? bodyValue : null,
      sortOrder: Number(sortOrder),
      published,
      publishFrom: fromIso,
      publishTo: toIso,
      ...(page ? { version: page.version } : {}),
    };
    try {
      const saved = page ? await publicSiteAdminApi.updatePage(page.id, input) : await publicSiteAdminApi.createPage(input);
      await refreshPublicData().catch(() => undefined);
      await queryClient.invalidateQueries({ queryKey: CMS_PAGES_KEY });
      toast.success(page ? t("saved") : t("created"));
      if (!page) router.replace(`/panel/admin/publicsite/pages/${saved.id}`);
    } catch (err) {
      setError(isApiError(err) && err.rawCode === "slug_taken" ? t("slugTaken") : isApiError(err) && err.rawCode === "invalid_window" ? t("invalidWindow") : problem(err));
      if (isApiError(err) && err.code === "stale_version") void queryClient.invalidateQueries({ queryKey: CMS_PAGES_KEY });
    } finally {
      setPending(false);
    }
  };

  const remove = async () => {
    if (!page) return;
    await publicSiteAdminApi.deletePage(page.id);
    await refreshPublicData().catch(() => undefined);
    await queryClient.invalidateQueries({ queryKey: CMS_PAGES_KEY });
    toast.success(t("deleted"));
    router.replace("/panel/admin/publicsite/pages");
  };

  return (
    <form onSubmit={submit} noValidate className="flex flex-col gap-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <Button asChild variant="ghost" size="sm">
          <Link href="/panel/admin/publicsite/pages">
            <ArrowLeft aria-hidden="true" />
            {t("backToList")}
          </Link>
        </Button>
        <div className="flex items-center gap-2">
          <Badge variant={state === "live" ? "success" : state === "scheduled" ? "warning" : "outline"}>{t(`state.${state}`)}</Badge>
          {page && page.kind === "PAGE" && pageState(page) === "live" ? (
            <Button asChild variant="secondary" size="sm">
              <a href={`/${locale}/pages/${page.slug}`} target="_blank" rel="noopener">
                <ExternalLink aria-hidden="true" />
                {t("viewOnSiteShort")}
              </a>
            </Button>
          ) : null}
        </div>
      </div>

      {error ? <Callout variant="danger">{error}</Callout> : null}

      <Card>
        <CardHeader>
          <CardTitle>{t("settingsTitle")}</CardTitle>
          <CardDescription>{t("settingsDescription")}</CardDescription>
        </CardHeader>
        <CardContent className="grid gap-5 sm:grid-cols-2 lg:grid-cols-4">
          <FormField label={t("kind")} required>
            {(p) => (
              <Select<CmsKind> {...p} value={kind} onValueChange={setKind} options={CMS_KINDS.map((k) => ({ value: k, label: t(KIND_KEYS[k]) }))} />
            )}
          </FormField>
          <FormField label={t("slug")} hint={t("slugHint")} error={touched && !slugOk ? t("slugInvalid") : undefined} className="lg:col-span-2">
            {(p) => (
              <Input {...p} value={slug} onChange={(e) => setSlug(e.target.value.toLowerCase())} spellCheck={false} className="font-mono" maxLength={120} />
            )}
          </FormField>
          <FormField label={t("sortOrder")} error={touched && !orderOk ? t("sortOrderInvalid") : undefined}>
            {(p) => <Input {...p} value={sortOrder} inputMode="numeric" onChange={(e) => setSortOrder(e.target.value)} />}
          </FormField>
          <div className="flex items-center gap-3 sm:col-span-2 lg:col-span-4">
            <Switch id={`${ids}-pub`} checked={published} onCheckedChange={setPublished} aria-describedby={`${ids}-pub-hint`} />
            <div className="flex flex-col">
              <Label htmlFor={`${ids}-pub`}>{t("published")}</Label>
              <p id={`${ids}-pub-hint`} className="text-xs text-muted">
                {t("publishedHint")}
              </p>
            </div>
          </div>
          <FormField label={t("publishFrom")} hint={t("windowHint")} className="lg:col-span-2">
            {(p) => <Input {...p} type="datetime-local" value={from} onChange={(e) => setFrom(e.target.value)} />}
          </FormField>
          <FormField label={t("publishTo")} error={touched && !windowOk ? t("invalidWindow") : undefined} className="lg:col-span-2">
            {(p) => <Input {...p} type="datetime-local" value={to} onChange={(e) => setTo(e.target.value)} />}
          </FormField>
        </CardContent>
      </Card>

      <Card>
        <CardHeader className="sm:flex-row sm:items-start sm:justify-between sm:gap-4">
          <div className="flex flex-col gap-1">
            <CardTitle>{t("contentTitle")}</CardTitle>
            <CardDescription>{t("contentDescription")}</CardDescription>
          </div>
          <div className="flex items-center gap-2">
            <Switch id={`${ids}-preview`} checked={preview} onCheckedChange={setPreview} />
            <Label htmlFor={`${ids}-preview`} className="flex items-center gap-1.5">
              <Eye className="size-4 text-muted" aria-hidden="true" />
              {t("preview")}
            </Label>
          </div>
        </CardHeader>
        <CardContent>
          <Tabs value={tab} onValueChange={(v) => setTab(v as LocaleCode)}>
            <TabsList aria-label={t("languageTabs")}>
              {LOCALE_CODES.map((l) => {
                const required = requiredLocales.includes(l);
                const isMissing = required && !title[l].trim();
                return (
                  <TabsTrigger key={l} value={l} lang={l}>
                    {tl(l)}
                    {required ? <span className="text-xs text-muted">{`(${t("required")})`}</span> : null}
                    {isMissing && touched ? <span className="size-1.5 rounded-full bg-danger" aria-label={t("missing")} /> : null}
                  </TabsTrigger>
                );
              })}
            </TabsList>
            {LOCALE_CODES.map((l) => (
              <TabsContent key={l} value={l} className="mt-4 flex flex-col gap-4">
                <FormField
                  label={t("titleField")}
                  required={requiredLocales.includes(l)}
                  error={touched && requiredLocales.includes(l) && !title[l].trim() ? t("titleRequired") : undefined}
                >
                  {(p) => <Input {...p} lang={l} value={title[l]} onChange={(e) => setTitle({ ...title, [l]: e.target.value })} maxLength={300} />}
                </FormField>
                <div className={preview ? "grid gap-4 lg:grid-cols-2" : "flex flex-col"}>
                  <FormField label={t("bodyField")} hint={t("markdownHint")}>
                    {(p) => (
                      <Textarea
                        {...p}
                        lang={l}
                        value={body[l]}
                        onChange={(e) => setBody({ ...body, [l]: e.target.value })}
                        rows={16}
                        className="font-mono text-sm"
                      />
                    )}
                  </FormField>
                  {preview ? (
                    <section aria-label={t("previewOf", { language: tl(l) })} className="flex flex-col gap-1.5">
                      <p className="text-sm font-medium">{t("preview")}</p>
                      <div className="min-h-40 rounded-md border border-border bg-bg p-4">
                        {title[l].trim() ? <p className="mb-3 font-serif text-2xl font-semibold">{title[l]}</p> : null}
                        {body[l].trim() ? (
                          <Markdown source={body[l]} lang={l} locale={locale} headingOffset={1} />
                        ) : (
                          <p className="text-sm text-muted">{t("previewEmpty")}</p>
                        )}
                      </div>
                    </section>
                  ) : null}
                </div>
              </TabsContent>
            ))}
          </Tabs>
        </CardContent>
        <CardFooter className="sm:justify-between">
          {page ? (
            <Button variant="ghost" className="text-danger" onClick={() => setConfirmDelete(true)}>
              <Trash2 aria-hidden="true" />
              {t("delete")}
            </Button>
          ) : (
            <span />
          )}
          <Button type="submit" loading={pending}>
            {tc("save")}
          </Button>
        </CardFooter>
      </Card>

      {page ? (
        <ConfirmDialog
          open={confirmDelete}
          onOpenChange={setConfirmDelete}
          title={t("deleteTitle")}
          description={t("deleteDescription")}
          confirmLabel={t("delete")}
          destructive
          onConfirm={async () => {
            await remove();
          }}
        />
      ) : null}
    </form>
  );
}
