"use client";

import { useLocale, useTranslations } from "next-intl";
import { useMemo } from "react";
import { Combobox } from "@/components/ui/combobox";
import type { Uuid } from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { buildTree, flattenTree, isActiveUnit, useUnitNames } from "./units";

export interface UnitPickerProps {
  value: Uuid | null;
  onChange: (id: Uuid | null) => void;
  /** Units that cannot be chosen (e.g. the subtree of a unit being moved). */
  exclude?: ReadonlySet<Uuid>;
  includeInactive?: boolean;
  /** Restrict to these unit type codes. */
  unitTypes?: readonly string[];
  id?: string;
  disabled?: boolean;
  placeholder?: string;
  "aria-describedby"?: string;
  "aria-invalid"?: true;
  "aria-required"?: true;
  "aria-label"?: string;
}

/** Searchable unit selector; options are listed in tree order with their parent path. */
export function UnitPicker({ value, onChange, exclude, includeInactive, unitTypes, placeholder, ...rest }: UnitPickerProps) {
  const locale = useLocale();
  const t = useTranslations("org");
  const { units, path } = useUnitNames();

  const options = useMemo(() => {
    const nodes = flattenTree(buildTree(units.data ?? [], locale));
    return nodes
      .filter((n) => includeInactive || isActiveUnit(n.unit))
      .filter((n) => !unitTypes || unitTypes.length === 0 || unitTypes.includes(n.unit.unitType))
      .map((n) => {
        const parentPath = n.unit.parentId ? path(n.unit.parentId) : "";
        return {
          value: n.unit.id,
          label: resolveText(n.unit.name, locale),
          description: parentPath || undefined,
          disabled: exclude?.has(n.unit.id),
        };
      });
  }, [units.data, locale, includeInactive, unitTypes, exclude, path]);

  return (
    <Combobox
      {...rest}
      value={value}
      onChange={(v) => onChange(v)}
      options={options}
      loading={units.isPending}
      placeholder={placeholder ?? t("pickUnit")}
    />
  );
}
