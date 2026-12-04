"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Lock, Pencil, Plus, ShieldCheck } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { Fragment, useMemo, useState } from "react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Checkbox } from "@/components/ui/checkbox";
import { EmptyState } from "@/components/ui/empty-state";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "@/components/ui/toast";
import { accessApi } from "@/lib/api/endpoints";
import type { LocaleCode, PermissionInfo, Role } from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { areaOf, dashboardAtom, isKnownPermission, PERMISSION_AREAS, PERMISSION_KEYS, type PermissionArea } from "@/lib/permissions";
import { useProblemMessage } from "@/lib/use-messages";
import { RoleDialog, type RoleDialogState } from "./role-dialog";

type Draft = Record<string, Set<string>>;

function sameSet(a: ReadonlySet<string>, b: readonly string[]) {
  return a.size === b.length && b.every((x) => a.has(x));
}

/**
 * Permission matrix: rows are permission atoms grouped by area, columns are roles. Edits are
 * collected as a draft and saved per changed role (PUT /roles/{code}).
 */
export function RolesAdmin({ requiredLocales }: { requiredLocales: readonly LocaleCode[] }) {
  const t = useTranslations("roles");
  const tp = useTranslations("permissions");
  const ta = useTranslations("permissionAreas");
  const tc = useTranslations("common");
  const locale = useLocale();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const permissions = useQuery({ queryKey: ["admin", "permissions"], queryFn: accessApi.permissions, staleTime: Infinity });
  const roles = useQuery({ queryKey: ["admin", "roles"], queryFn: accessApi.roles });
  const [draft, setDraft] = useState<Draft>({});
  const [saving, setSaving] = useState(false);
  const [dialog, setDialog] = useState<RoleDialogState>(null);

  const grouped = useMemo(() => {
    const map = new Map<PermissionArea, PermissionInfo[]>();
    for (const p of permissions.data ?? []) {
      const area = areaOf(p.code);
      map.set(area, [...(map.get(area) ?? []), p]);
    }
    return PERMISSION_AREAS.filter((a) => map.has(a)).map((a) => ({ area: a, items: map.get(a) ?? [] }));
  }, [permissions.data]);

  const label = (code: string) => {
    if (isKnownPermission(code)) return tp(PERMISSION_KEYS[code]);
    const atom = dashboardAtom(code);
    if (atom) return tp(atom.kind === "named" ? "statsDashboardNamed" : "statsDashboardView", { dashboard: atom.dashboard });
    return code;
  };
  const roleLabel = (r: Role) => resolveText(r.name, locale) || r.code;
  const effective = (r: Role): ReadonlySet<string> => draft[r.code] ?? new Set(r.permissions);

  const toggle = (r: Role, code: string, on: boolean) => {
    const next = new Set(effective(r));
    if (on) next.add(code);
    else next.delete(code);
    setDraft((d) => {
      const copy = { ...d };
      if (sameSet(next, r.permissions)) delete copy[r.code];
      else copy[r.code] = next;
      return copy;
    });
  };

  const dirtyCodes = Object.keys(draft);

  const save = async () => {
    if (!roles.data) return;
    setSaving(true);
    const remaining: Draft = { ...draft };
    try {
      for (const code of dirtyCodes) {
        const role = roles.data.find((r) => r.code === code);
        const perms = draft[code];
        if (!role || !perms) continue;
        await accessApi.updateRole(code, {
          version: role.version,
          name: role.name,
          description: role.description,
          permissions: [...perms].sort(),
        });
        delete remaining[code];
      }
      toast.success(t("saved"));
    } catch (e) {
      toast.error(problem(e));
    } finally {
      setDraft(remaining);
      setSaving(false);
      await queryClient.invalidateQueries({ queryKey: ["admin", "roles"] });
    }
  };

  if (permissions.isError || roles.isError) {
    return <Callout variant="danger">{problem(permissions.error ?? roles.error)}</Callout>;
  }
  if (permissions.isPending || roles.isPending) {
    return (
      <div className="flex flex-col gap-2" aria-busy="true">
        {Array.from({ length: 8 }, (_, i) => (
          <Skeleton key={i} className="h-9 w-full" />
        ))}
      </div>
    );
  }
  if (roles.data.length === 0) {
    return <EmptyState icon={ShieldCheck} title={t("emptyTitle")} description={t("emptyBody")} />;
  }

  const roleList = roles.data;

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <p className="flex items-center gap-2 text-sm text-muted">
          <Lock className="size-4 text-warning" aria-hidden="true" />
          {t("privilegedHint")}
        </p>
        <Button onClick={() => setDialog({ mode: "create" })}>
          <Plus aria-hidden="true" />
          {t("createRole")}
        </Button>
      </div>

      <div className="overflow-hidden rounded-lg border border-border bg-surface shadow-card">
        <div className="max-h-[70vh] overflow-auto">
          <table className="w-full border-separate border-spacing-0 text-sm">
            <caption className="sr-only">{t("matrixCaption")}</caption>
            <thead>
              <tr>
                <th
                  scope="col"
                  className="sticky top-0 left-0 z-20 min-w-64 border-e border-b border-border bg-surface-2 px-4 py-3 text-start text-xs font-semibold tracking-wide text-muted uppercase"
                >
                  {t("permission")}
                </th>
                {roleList.map((r) => (
                  <th
                    key={r.code}
                    scope="col"
                    className="sticky top-0 z-10 min-w-36 border-b border-border bg-surface-2 px-3 py-3 text-start align-bottom"
                  >
                    <div className="flex flex-col gap-1">
                      <span className="text-sm leading-snug font-semibold text-fg">{roleLabel(r)}</span>
                      <span className="font-mono text-xs text-muted">{r.code}</span>
                      <div className="flex items-center gap-1">
                        <Badge variant={r.systemRole ? "outline" : "accent"}>
                          {r.systemRole ? t("systemRole") : t("customRole")}
                        </Badge>
                        <Button
                          variant="ghost"
                          size="icon-sm"
                          className="size-7"
                          aria-label={`${t("editRole")}: ${roleLabel(r)}`}
                          onClick={() => setDialog({ mode: "edit", role: r })}
                        >
                          <Pencil aria-hidden="true" />
                        </Button>
                      </div>
                    </div>
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {grouped.map(({ area, items }) => (
                <Fragment key={area}>
                  <tr>
                    <th
                      scope="colgroup"
                      colSpan={roleList.length + 1}
                      className="sticky left-0 border-b border-border bg-surface px-4 pt-5 pb-2 text-start font-serif text-sm font-semibold"
                    >
                      {ta(area)}
                    </th>
                  </tr>
                  {items.map((p) => (
                    <tr key={p.code} className="group">
                      <th
                        scope="row"
                        className="sticky left-0 z-[5] border-e border-b border-border bg-surface px-4 py-2 text-start font-normal group-hover:bg-surface-2"
                      >
                        <div className="flex items-start gap-2">
                          <div className="flex min-w-0 flex-col">
                            <span className="text-sm">{label(p.code)}</span>
                            <span className="font-mono text-xs text-muted">{p.code}</span>
                          </div>
                          {p.privileged ? (
                            <Badge variant="warning" className="ms-auto" title={t("privilegedHint")}>
                              <Lock aria-hidden="true" />
                              {t("privileged")}
                            </Badge>
                          ) : null}
                        </div>
                      </th>
                      {roleList.map((r) => {
                        const checked = effective(r).has(p.code);
                        const changed = !!draft[r.code] && checked !== r.permissions.includes(p.code);
                        return (
                          <td
                            key={r.code}
                            className={
                              "border-b border-border px-3 py-2 text-center group-hover:bg-surface-2 " +
                              (changed ? "bg-accent-soft" : "")
                            }
                          >
                            <Checkbox
                              checked={checked}
                              onCheckedChange={(v) => toggle(r, p.code, v === true)}
                              aria-label={t("toggle", { role: roleLabel(r), permission: label(p.code) })}
                              disabled={saving}
                            />
                          </td>
                        );
                      })}
                    </tr>
                  ))}
                </Fragment>
              ))}
            </tbody>
          </table>
        </div>
      </div>

      {dirtyCodes.length > 0 ? (
        <div className="sticky bottom-4 z-20 flex flex-col gap-3 rounded-lg border border-accent/30 bg-surface p-4 shadow-overlay sm:flex-row sm:items-center sm:justify-between">
          <p className="text-sm font-medium" aria-live="polite">
            {t("unsavedCount", { count: dirtyCodes.length })}
          </p>
          <div className="flex gap-2">
            <Button variant="secondary" onClick={() => setDraft({})} disabled={saving}>
              {t("discard")}
            </Button>
            <Button onClick={save} loading={saving}>
              {saving ? tc("saving") : t("saveChanges")}
            </Button>
          </div>
        </div>
      ) : null}

      <RoleDialog state={dialog} onClose={() => setDialog(null)} requiredLocales={requiredLocales} />
    </div>
  );
}
