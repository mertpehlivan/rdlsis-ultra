"use client";

import { useQuery } from "@tanstack/react-query";
import { formsApi } from "@/lib/api/endpoints";
import type { LocalizedText, RecordGroup, RecordTypeView } from "@/lib/api/types";

export const TYPES_KEY = ["forms", "types"] as const;
export const GROUPS_KEY = ["forms", "groups"] as const;

export function useRecordTypes() {
  return useQuery({ queryKey: TYPES_KEY, queryFn: formsApi.types, staleTime: 60_000 });
}

/** Record-type groups from the API (record_group reference list): names and order are never hard-coded. */
export function useRecordGroups() {
  return useQuery({ queryKey: GROUPS_KEY, queryFn: formsApi.groups, staleTime: 5 * 60_000 });
}

export interface TypeGroup {
  group: string;
  /** Group label from the API; null when the group is not in the record_group list. */
  name: LocalizedText | null;
  types: RecordTypeView[];
}

/**
 * Record types grouped by groupCode: groups in the order of the record_group list (GET /forms/groups, or
 * the types' groupSortOrder), groups unknown to the list last by code; types keep the server's order.
 */
export function groupTypes(types: readonly RecordTypeView[], groups: readonly RecordGroup[] = []): TypeGroup[] {
  const known = new Map(groups.map((g) => [g.code, g]));
  const out = new Map<string, TypeGroup & { order: number | null }>();
  for (const t of types) {
    let g = out.get(t.groupCode);
    if (!g) {
      const listed = known.get(t.groupCode);
      g = {
        group: t.groupCode,
        name: listed?.name ?? t.groupName ?? null,
        order: listed?.sortOrder ?? t.groupSortOrder ?? null,
        types: [],
      };
      out.set(t.groupCode, g);
    }
    g.types.push(t);
  }
  return [...out.values()]
    .sort((a, b) => {
      if (a.order !== null && b.order !== null && a.order !== b.order) return a.order - b.order;
      if (a.order === null && b.order !== null) return 1;
      if (b.order === null && a.order !== null) return -1;
      return a.group.localeCompare(b.group);
    })
    .map(({ group, name, types: list }) => ({ group, name, types: list }));
}
