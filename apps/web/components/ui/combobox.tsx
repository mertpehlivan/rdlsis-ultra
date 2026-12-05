"use client";

import { Check, ChevronsUpDown, Loader2, X } from "lucide-react";
import { useTranslations } from "next-intl";
import { useEffect, useId, useMemo, useRef, useState, type KeyboardEvent, type ReactNode } from "react";
import { cn } from "@/lib/utils";
import { fieldBase } from "./input";

export interface ComboboxOption {
  value: string;
  label: string;
  /** Secondary line (e.g. the unit path or a list code). */
  description?: string;
  /** Decorative leading visual (e.g. a person's photo). */
  media?: ReactNode;
  disabled?: boolean;
}

export interface ComboboxProps {
  value: string | null;
  onChange: (value: string | null, option: ComboboxOption | null) => void;
  options: readonly ComboboxOption[];
  /** Label of the selected value when it is not among `options` (remote search). */
  selectedLabel?: string;
  placeholder?: string;
  /** Remote search: called with the typed text; the caller supplies matching `options`. */
  onQueryChange?: (query: string) => void;
  /** Minimum characters before remote results are expected (shows a hint until reached). */
  minQueryLength?: number;
  loading?: boolean;
  clearable?: boolean;
  disabled?: boolean;
  id?: string;
  className?: string;
  "aria-describedby"?: string;
  "aria-invalid"?: true;
  "aria-required"?: true;
  "aria-label"?: string;
}

const MAX_RENDERED = 80;

function fold(s: string): string {
  return s
    .toLocaleLowerCase()
    .normalize("NFD")
    .replace(/\p{Diacritic}/gu, "")
    .replace(/ı/g, "i")
    .replace(/ə/g, "e");
}

/**
 * Searchable single-select (WAI-ARIA combobox with a listbox popup). Filters locally unless
 * `onQueryChange` is given, in which case the caller provides the matching options.
 */
export function Combobox({
  value,
  onChange,
  options,
  selectedLabel,
  placeholder,
  onQueryChange,
  minQueryLength = 0,
  loading = false,
  clearable = true,
  disabled,
  id,
  className,
  ...aria
}: ComboboxProps) {
  const t = useTranslations("ui");
  const generated = useId();
  const inputId = id ?? generated;
  const listId = `${inputId}-list`;
  const wrapper = useRef<HTMLDivElement>(null);
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState("");
  const [active, setActive] = useState(0);

  const selected = options.find((o) => o.value === value) ?? null;
  const shownLabel = selected?.label ?? (value ? (selectedLabel ?? value) : "");

  const filtered = useMemo(() => {
    if (onQueryChange || !query.trim()) return options;
    const q = fold(query.trim());
    return options.filter((o) => fold(o.label).includes(q) || (o.description && fold(o.description).includes(q)));
  }, [options, query, onQueryChange]);
  const visible = filtered.slice(0, MAX_RENDERED);
  const tooShort = !!onQueryChange && query.trim().length < minQueryLength;

  useEffect(() => {
    if (!open) return;
    const onDown = (e: MouseEvent) => {
      if (wrapper.current && !wrapper.current.contains(e.target as Node)) {
        setOpen(false);
        setQuery("");
      }
    };
    document.addEventListener("mousedown", onDown);
    return () => document.removeEventListener("mousedown", onDown);
  }, [open]);

  const choose = (o: ComboboxOption) => {
    if (o.disabled) return;
    onChange(o.value, o);
    setOpen(false);
    setQuery("");
  };

  const typed = (text: string) => {
    setQuery(text);
    setActive(0);
    setOpen(true);
    onQueryChange?.(text);
  };

  const onKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key === "ArrowDown") {
      e.preventDefault();
      setOpen(true);
      setActive((a) => Math.min(a + 1, Math.max(visible.length - 1, 0)));
    } else if (e.key === "ArrowUp") {
      e.preventDefault();
      setActive((a) => Math.max(a - 1, 0));
    } else if (e.key === "Enter") {
      if (open && visible[active]) {
        e.preventDefault();
        choose(visible[active]);
      }
    } else if (e.key === "Escape") {
      if (open) {
        e.preventDefault();
        setOpen(false);
        setQuery("");
      }
    } else if (e.key === "Home" && open) {
      setActive(0);
    } else if (e.key === "End" && open) {
      setActive(Math.max(visible.length - 1, 0));
    }
  };

  const activeId = open && visible[active] ? `${listId}-${active}` : undefined;

  return (
    <div ref={wrapper} className={cn("relative", className)}>
      <input
        id={inputId}
        type="text"
        role="combobox"
        aria-expanded={open}
        aria-controls={listId}
        aria-autocomplete="list"
        aria-activedescendant={activeId}
        autoComplete="off"
        spellCheck={false}
        disabled={disabled}
        placeholder={shownLabel || placeholder}
        value={open ? query : shownLabel}
        onFocus={() => setOpen(true)}
        onClick={() => setOpen(true)}
        onChange={(e) => typed(e.target.value)}
        onKeyDown={onKeyDown}
        className={cn(fieldBase, "h-10 ps-3 pe-16", open && shownLabel && "placeholder:text-fg/70")}
        {...aria}
      />
      <div className="absolute inset-y-0 end-0 flex items-center gap-0.5 pe-2">
        {loading ? <Loader2 className="size-4 animate-spin text-muted" aria-hidden="true" /> : null}
        {clearable && value && !disabled ? (
          <button
            type="button"
            className="inline-flex size-6 items-center justify-center rounded text-muted hover:bg-surface-2 hover:text-fg"
            aria-label={t("clearSelection")}
            onClick={() => {
              onChange(null, null);
              setQuery("");
            }}
          >
            <X className="size-3.5" aria-hidden="true" />
          </button>
        ) : null}
        <ChevronsUpDown className="size-4 text-muted" aria-hidden="true" />
      </div>
      {open ? (
        <ul
          id={listId}
          role="listbox"
          className="absolute z-50 mt-1 max-h-64 w-full overflow-y-auto rounded-md border border-border bg-surface p-1 text-sm shadow-overlay animate-fade-in"
        >
          {tooShort ? (
            <li className="px-3 py-2 text-muted">{t("typeToSearch", { count: minQueryLength })}</li>
          ) : visible.length === 0 ? (
            <li className="px-3 py-2 text-muted">{loading ? t("searching") : t("noMatches")}</li>
          ) : (
            visible.map((o, i) => {
              const isSelected = o.value === value;
              return (
                <li
                  key={o.value}
                  id={`${listId}-${i}`}
                  role="option"
                  aria-selected={isSelected}
                  aria-disabled={o.disabled || undefined}
                  onMouseDown={(e) => e.preventDefault()}
                  onMouseEnter={() => setActive(i)}
                  onClick={() => choose(o)}
                  className={cn(
                    "relative flex cursor-default items-center gap-2.5 rounded-sm py-1.5 ps-8 pe-3 select-none",
                    i === active && "bg-surface-2",
                    o.disabled && "opacity-50",
                  )}
                >
                  {isSelected ? (
                    <Check className="absolute start-2 top-2 size-4 text-accent" aria-hidden="true" />
                  ) : null}
                  {o.media}
                  <span className="flex min-w-0 flex-col">
                    <span>{o.label}</span>
                    {o.description ? <span className="text-xs text-muted">{o.description}</span> : null}
                  </span>
                </li>
              );
            })
          )}
          {filtered.length > MAX_RENDERED ? (
            <li className="px-3 py-1.5 text-xs text-muted">{t("refineSearch", { count: filtered.length })}</li>
          ) : null}
        </ul>
      ) : null}
    </div>
  );
}
