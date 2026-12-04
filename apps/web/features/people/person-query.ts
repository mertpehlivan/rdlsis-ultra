"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { peopleApi } from "@/lib/api/endpoints";
import type { Uuid } from "@/lib/api/types";

export const personKey = (id: Uuid) => ["admin", "person", id] as const;

export function usePerson(id: Uuid) {
  return useQuery({ queryKey: personKey(id), queryFn: () => peopleApi.get(id) });
}

/** Refetches the person (and the people list) after a change. */
export function useRefreshPerson(id: Uuid) {
  const queryClient = useQueryClient();
  return async () => {
    await queryClient.invalidateQueries({ queryKey: personKey(id) });
    void queryClient.invalidateQueries({ queryKey: ["admin", "people"] });
  };
}
