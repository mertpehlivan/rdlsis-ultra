"use client";

import { ChevronDown } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useMemo, useState } from "react";
import { groupTypes, useRecordGroups, useRecordTypes } from "@/features/forms/types-query";
import { Link, usePathname } from "@/i18n/navigation";
import { resolveText } from "@/lib/localized";
import { cn } from "@/lib/utils";
import { cvTypeHref, typeCodeParam } from "./cv-paths";

/**
 * Sidebar tree under "My CV": record-type groups that open to their types, each type a page of its own
 * (rdl-sis's researcher sidebar). Groups and types come from the form definitions, never hard-coded.
 */
export function CvNavTree({ cvHref, onNavigate }: { cvHref: string; onNavigate?: () => void }) {
  const t = useTranslations("nav");
  const locale = useLocale();
  const pathname = usePathname();
  const types = useRecordTypes();
  const recordGroups = useRecordGroups();
  const groups = useMemo(
    () => groupTypes((types.data ?? []).filter((x) => x.active && x.publishedVersion), recordGroups.data),
    [types.data, recordGroups.data],
  );
  const [toggled, setToggled] = useState<Record<string, boolean>>({});

  const prefix = `${cvHref}/type/`;
  const activeCode = pathname.startsWith(prefix) ? typeCodeParam(pathname.slice(prefix.length).split("/")[0]) : null;
  const activeGroup = activeCode ? groups.find((g) => g.types.some((x) => x.code === activeCode))?.group : undefined;

  if (groups.length === 0) return null;

  return (
    <ul aria-label={t("cvRecordTypes")} className="ms-5 mt-0.5 mb-1 flex flex-col gap-0.5 border-s border-border ps-2">
      {groups.map((g) => {
        const open = toggled[g.group] ?? g.group === activeGroup;
        const label = resolveText(g.name, locale) || g.group;
        const listId = `cv-nav-${g.group}`;
        return (
          <li key={g.group}>
            <button
              type="button"
              aria-expanded={open}
              aria-controls={listId}
              onClick={() => setToggled((s) => ({ ...s, [g.group]: !open }))}
              className={cn(
                "flex w-full items-center gap-2 rounded-md px-2 py-1.5 text-start text-[13px] transition-colors hover:bg-surface-2",
                g.group === activeGroup ? "font-medium text-fg" : "text-muted hover:text-fg",
              )}
            >
              <span className="min-w-0 flex-1 truncate">{label}</span>
              <ChevronDown className={cn("size-3.5 shrink-0 opacity-60 transition-transform", open && "rotate-180")} aria-hidden="true" />
            </button>
            {open ? (
              <ul id={listId} className="ms-2 flex flex-col gap-0.5 border-s border-border py-0.5 ps-2">
                {g.types.map((type) => {
                  const active = type.code === activeCode;
                  return (
                    <li key={type.code}>
                      <Link
                        href={cvTypeHref(cvHref, type.code)}
                        onClick={onNavigate}
                        aria-current={active ? "page" : undefined}
                        className={cn(
                          "block rounded-md px-2 py-1 text-[13px] leading-snug transition-colors",
                          // Selected type filled with the accent colour, as in the rdl-sis sidebar.
                          active ? "bg-accent font-semibold text-accent-fg shadow-card" : "text-muted hover:bg-surface-2 hover:text-fg",
                        )}
                      >
                        {resolveText(type.name, locale) || type.code}
                      </Link>
                    </li>
                  );
                })}
              </ul>
            ) : null}
          </li>
        );
      })}
    </ul>
  );
}
