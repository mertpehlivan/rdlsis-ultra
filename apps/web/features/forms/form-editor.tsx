"use client";

import { useLocale, useTranslations } from "next-intl";
import { useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Callout } from "@/components/ui/callout";
import { Skeleton } from "@/components/ui/skeleton";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import type { LocaleCode } from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { useProblemMessage } from "@/lib/use-messages";
import { FormBuilder } from "./builder/form-builder";
import { useGroupLabel } from "./labels";
import { TypeSettings } from "./type-settings";
import { useRecordTypes } from "./types-query";
import { VersionsPanel } from "./versions-panel";

export function FormEditor({ code, requiredLocales }: { code: string; requiredLocales: readonly LocaleCode[] }) {
  const t = useTranslations("forms");
  const tk = useTranslations("forms.coreKind");
  const locale = useLocale();
  const problem = useProblemMessage();
  const groupLabel = useGroupLabel();
  const types = useRecordTypes();
  const [tab, setTab] = useState("builder");
  const type = types.data?.find((x) => x.code === code);

  if (types.isPending) return <Skeleton className="h-32 w-full" />;
  if (types.isError) return <Callout variant="danger">{problem(types.error)}</Callout>;
  if (!type) return <Callout variant="danger">{t("typeNotFound", { code })}</Callout>;

  return (
    <div className="flex flex-col gap-5">
      <div className="flex flex-wrap items-center gap-2">
        <span className="font-serif text-xl font-semibold">{resolveText(type.name, locale) || type.code}</span>
        <code className="font-mono text-sm text-muted">{type.code}</code>
        <Badge variant="outline">{tk(type.coreKind)}</Badge>
        <Badge variant="outline">{groupLabel(type.groupCode)}</Badge>
        {type.publishedVersion ? (
          <Badge variant="success">{t("publishedVersion", { version: type.publishedVersion })}</Badge>
        ) : (
          <Badge variant="warning">{t("notPublished")}</Badge>
        )}
        {!type.active ? <Badge variant="neutral">{t("inactive")}</Badge> : null}
      </div>
      <Tabs value={tab} onValueChange={setTab}>
        <TabsList aria-label={t("editorSections")}>
          <TabsTrigger value="builder">{t("tabBuilder")}</TabsTrigger>
          <TabsTrigger value="settings">{t("tabSettings")}</TabsTrigger>
          <TabsTrigger value="versions">{t("tabVersions")}</TabsTrigger>
        </TabsList>
        <TabsContent value="builder" className="mt-5">
          <FormBuilder code={code} requiredLocales={requiredLocales} />
        </TabsContent>
        <TabsContent value="settings" className="mt-5">
          <TypeSettings key={type.version} type={type} requiredLocales={requiredLocales} />
        </TabsContent>
        <TabsContent value="versions" className="mt-5">
          <VersionsPanel code={code} onRestored={() => setTab("builder")} />
        </TabsContent>
      </Tabs>
    </div>
  );
}
