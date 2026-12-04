"use client";

import { useQuery } from "@tanstack/react-query";
import { useLocale } from "next-intl";
import { useCallback, useMemo } from "react";
import { orgApi } from "@/lib/api/endpoints";
import type { OrgUnit, Uuid } from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { todayIso } from "@/lib/utils";

export const UNITS_KEY = ["org", "units"] as const;

/** The whole unit tree (flat list); units are not personal data, any signed-in user may read it. */
export function useUnits() {
  return useQuery({ queryKey: UNITS_KEY, queryFn: orgApi.units, staleTime: 60_000 });
}

export function isActiveUnit(u: OrgUnit, today = todayIso()): boolean {
  return (!u.validFrom || u.validFrom <= today) && (!u.validTo || u.validTo >= today);
}

export interface UnitNode {
  unit: OrgUnit;
  depth: number;
  children: UnitNode[];
}

/** Builds the tree from the flat list; siblings ordered by sortOrder, then name. */
export function buildTree(units: readonly OrgUnit[], locale: string): UnitNode[] {
  const byParent = new Map<string | null, OrgUnit[]>();
  const ids = new Set(units.map((u) => u.id));
  for (const u of units) {
    const parent = u.parentId && ids.has(u.parentId) ? u.parentId : null;
    const list = byParent.get(parent) ?? [];
    list.push(u);
    byParent.set(parent, list);
  }
  const collator = new Intl.Collator(locale, { sensitivity: "base", numeric: true });
  const build = (parent: string | null, depth: number): UnitNode[] =>
    (byParent.get(parent) ?? [])
      .sort((a, b) => a.sortOrder - b.sortOrder || collator.compare(resolveText(a.name, locale), resolveText(b.name, locale)))
      .map((unit) => ({ unit, depth, children: build(unit.id, depth + 1) }));
  return build(null, 0);
}

export function flattenTree(nodes: UnitNode[]): UnitNode[] {
  return nodes.flatMap((n) => [n, ...flattenTree(n.children)]);
}

/** Ids of the unit and all its descendants. */
export function subtreeIds(units: readonly OrgUnit[], rootId: Uuid): Set<Uuid> {
  const out = new Set<Uuid>([rootId]);
  let grew = true;
  while (grew) {
    grew = false;
    for (const u of units) {
      if (u.parentId && out.has(u.parentId) && !out.has(u.id)) {
        out.add(u.id);
        grew = true;
      }
    }
  }
  return out;
}

/** Name lookup and "Faculty › Department" paths for the current locale. */
export function useUnitNames() {
  const locale = useLocale();
  const units = useUnits();
  const byId = useMemo(() => new Map((units.data ?? []).map((u) => [u.id, u])), [units.data]);
  const name = useCallback(
    (id: Uuid | null | undefined) => {
      const u = id ? byId.get(id) : undefined;
      return u ? resolveText(u.name, locale) : "";
    },
    [byId, locale],
  );
  const path = useCallback(
    (id: Uuid | null | undefined) => {
      const parts: string[] = [];
      let current = id ? byId.get(id) : undefined;
      let guard = 0;
      while (current && guard++ < 50) {
        parts.unshift(resolveText(current.name, locale));
        current = current.parentId ? byId.get(current.parentId) : undefined;
      }
      return parts.join(" › ");
    },
    [byId, locale],
  );
  return { units, byId, name, path };
}
