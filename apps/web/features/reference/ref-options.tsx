"use client";

import { useQuery } from "@tanstack/react-query";
import { useLocale, useTranslations } from "next-intl";
import { useCallback, useMemo } from "react";
import { Combobox } from "@/components/ui/combobox";
import { refApi } from "@/lib/api/endpoints";

/** Active options of a reference list, labels resolved for the UI locale (cached 5 min). */
export function useRefOptions(list: string | null | undefined) {
  const locale = useLocale();
  return useQuery({
    queryKey: ["ref", list, locale],
    queryFn: () => refApi.options(list ?? "", locale),
    enabled: !!list,
    staleTime: 5 * 60_000,
  });
}

/** code → label for a list (falls back to the code while loading or for retired codes). */
export function useRefLabel(list: string | null | undefined) {
  const options = useRefOptions(list);
  const byCode = useMemo(() => new Map((options.data ?? []).map((o) => [o.code, o.label])), [options.data]);
  return useCallback((code: string | null | undefined) => (code ? (byCode.get(code) ?? code) : ""), [byCode]);
}

export interface RefSelectProps {
  list: string;
  value: string | null;
  onChange: (code: string | null) => void;
  /** Codes that cannot be chosen (e.g. already selected in a multi-select). */
  exclude?: readonly string[];
  /** Restrict to these codes (e.g. allowed unit types). */
  only?: readonly string[];
  id?: string;
  disabled?: boolean;
  placeholder?: string;
  clearable?: boolean;
  "aria-describedby"?: string;
  "aria-invalid"?: true;
  "aria-required"?: true;
  "aria-label"?: string;
}

export function RefSelect({ list, value, onChange, exclude, only, placeholder, ...rest }: RefSelectProps) {
  const t = useTranslations("ui");
  const options = useRefOptions(list);
  const items = useMemo(
    () =>
      (options.data ?? [])
        .filter((o) => !only || only.includes(o.code))
        .map((o) => ({ value: o.code, label: o.label, disabled: exclude?.includes(o.code) })),
    [options.data, exclude, only],
  );
  return (
    <Combobox
      {...rest}
      value={value}
      onChange={(v) => onChange(v)}
      options={items}
      loading={options.isPending}
      placeholder={placeholder ?? t("choose")}
    />
  );
}
