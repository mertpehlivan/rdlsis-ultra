"use client";

import { useQuery } from "@tanstack/react-query";
import { useLocale } from "next-intl";
import { useState } from "react";
import { AcademicAvatar } from "@/components/public/academic-avatar";
import { Combobox } from "@/components/ui/combobox";
import { peopleApi } from "@/lib/api/endpoints";
import type { PersonOption } from "@/lib/api/types";
import { useDebounced } from "@/lib/use-debounced";

export interface PersonSearchProps {
  value: string | null;
  selectedLabel?: string;
  onSelect: (person: PersonOption | null) => void;
  placeholder?: string;
  id?: string;
  disabled?: boolean;
  exclude?: readonly string[];
  "aria-label"?: string;
  "aria-describedby"?: string;
  "aria-invalid"?: true;
  "aria-required"?: true;
}

/** Colleague search (GET /people/lookup): active people of the institution, public data only. */
export function PersonSearch({ value, selectedLabel, onSelect, exclude, ...rest }: PersonSearchProps) {
  const locale = useLocale();
  const [query, setQuery] = useState("");
  const q = useDebounced(query.trim(), 250);
  const results = useQuery({
    queryKey: ["people", "lookup", q, locale],
    queryFn: () => peopleApi.lookup(q, locale),
    enabled: q.length >= 2,
    staleTime: 60_000,
  });
  const people = results.data ?? [];
  return (
    <Combobox
      {...rest}
      value={value}
      selectedLabel={selectedLabel}
      onQueryChange={setQuery}
      minQueryLength={2}
      loading={results.isFetching}
      options={people.map((p) => ({
        value: p.id,
        label: p.displayName,
        description: p.unitName ?? undefined,
        media: p.photoVersion ? (
          // eslint-disable-next-line @next/next/no-img-element -- API-served avatar behind the session cookie
          <img
            src={`${peopleApi.avatarUrl(p.id)}?v=${encodeURIComponent(p.photoVersion)}`}
            alt=""
            className="size-8 shrink-0 rounded-full border border-border object-cover"
          />
        ) : (
          <AcademicAvatar className="size-8" />
        ),
        disabled: exclude?.includes(p.id),
      }))}
      onChange={(id) => onSelect(id ? (people.find((p) => p.id === id) ?? null) : null)}
    />
  );
}
