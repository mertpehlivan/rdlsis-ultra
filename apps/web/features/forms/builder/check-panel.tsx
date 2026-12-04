"use client";

import { CheckCircle2, Database } from "lucide-react";
import { useTranslations } from "next-intl";
import { Callout } from "@/components/ui/callout";
import type { CheckResult, SchemaProblem } from "@/lib/api/types";
import { useSchemaProblemText } from "../labels";

function ProblemList({ title, problems }: { title: string; problems: SchemaProblem[] }) {
  const text = useSchemaProblemText();
  if (problems.length === 0) return null;
  return (
    <section className="flex flex-col gap-1.5">
      <h3 className="text-sm font-semibold">{title}</h3>
      <ul className="flex flex-col divide-y divide-border rounded-md border border-danger/30">
        {problems.map((p, i) => (
          <li key={`${p.path}-${p.code}-${i}`} className="flex flex-col gap-0.5 px-3 py-2 text-sm sm:flex-row sm:items-baseline sm:gap-3">
            <code className="shrink-0 font-mono text-xs text-muted">{p.path}</code>
            <span>{text(p.code)}</span>
          </li>
        ))}
      </ul>
    </section>
  );
}

/** Result of draft/check or a blocked publish: schema errors, compatibility problems, migration size. */
export function CheckPanel({ result, blocked }: { result: CheckResult; blocked: boolean }) {
  const t = useTranslations("formBuilder");
  const ok = result.schemaErrors.length === 0 && result.compatibilityProblems.length === 0;
  return (
    <div className="flex flex-col gap-4" aria-live="polite">
      {ok ? (
        <Callout variant="success" title={t("checkOk")}>
          <span className="inline-flex items-center gap-1.5">
            <CheckCircle2 className="size-4 text-success" aria-hidden="true" />
            {t("checkOkBody")}
          </span>
        </Callout>
      ) : (
        <Callout variant="danger" title={blocked ? t("publishBlocked") : t("checkFailed")}>
          {t("checkFailedBody", { schema: result.schemaErrors.length, compat: result.compatibilityProblems.length })}
        </Callout>
      )}
      <ProblemList title={t("schemaErrors")} problems={result.schemaErrors} />
      <ProblemList title={t("compatibilityProblems")} problems={result.compatibilityProblems} />
      {!blocked ? (
        <p className="flex items-center gap-2 text-sm text-muted">
          <Database className="size-4" aria-hidden="true" />
          {t("recordsToMigrate", { count: result.recordsToMigrate })}
        </p>
      ) : null}
    </div>
  );
}
