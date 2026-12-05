"use client";

import { ArrowDown, ArrowUp, Mail, Trash2, UserPlus, UserRound, UsersRound } from "lucide-react";
import { useTranslations } from "next-intl";
import { useContext, useId, useState } from "react";
import { AcademicAvatar } from "@/components/public/academic-avatar";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/checkbox";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { peopleApi } from "@/lib/api/endpoints";
import { cn } from "@/lib/utils";
import { isValidOrcid, normalizeOrcid } from "../rules";
import { DynamicFormContext } from "../context";
import { InlineError, useFieldErrorText, type FieldProps } from "../shared";
import { PersonSearch } from "./person-search";

export interface Contributor {
  name: string;
  personId?: string | null;
  orcid?: string | null;
  role?: string | null;
  corresponding?: boolean;
}

/** Same label row on both columns, so the name and ORCID inputs line up. */
const fieldLabel = "text-xs leading-4 font-medium text-muted";

/**
 * Photo of an institution member (falls back to the academic placeholder when there is none or it may not be
 * shown); external authors always get the muted placeholder.
 */
function ContributorAvatar({ personId }: { personId?: string | null }) {
  const [failed, setFailed] = useState<string | null>(null);
  if (!personId || failed === personId) {
    return <AcademicAvatar className="size-10" muted={!personId} />;
  }
  return (
    // eslint-disable-next-line @next/next/no-img-element -- API-served avatar behind the session cookie
    <img
      src={peopleApi.avatarUrl(personId)}
      alt=""
      loading="lazy"
      decoding="async"
      onError={() => setFailed(personId)}
      className="size-10 shrink-0 rounded-full border border-border bg-accent-soft object-cover"
    />
  );
}

/**
 * Ordered author / participant list. Colleagues are linked through the people search (their
 * record then appears on their CV for confirmation); external authors are typed as free text.
 */
export function ContributorsField({ value, onChange, errors, disabled, label, control }: FieldProps<Contributor[]>) {
  const t = useTranslations("dynamicForm");
  const errorText = useFieldErrorText();
  const ctx = useContext(DynamicFormContext);
  const id = useId();
  const [searching, setSearching] = useState(false);
  const list: Contributor[] = Array.isArray(value) ? value : [];
  const set = (next: Contributor[]) => onChange(next);
  const update = (i: number, patch: Partial<Contributor>) => set(list.map((c, j) => (j === i ? { ...c, ...patch } : c)));
  const move = (i: number, d: -1 | 1) => {
    const j = i + d;
    if (j < 0 || j >= list.length) return;
    const next = [...list];
    [next[i], next[j]] = [next[j], next[i]];
    set(next);
  };
  const linkedIds = list.map((c) => c.personId).filter((x): x is string => !!x);
  const ownerMissing = !!ctx.ownerPersonId && !linkedIds.includes(ctx.ownerPersonId);

  return (
    <div className="flex flex-col gap-3" aria-describedby={control["aria-describedby"]}>
      {list.length > 0 ? (
        <ol className="flex flex-col gap-2" aria-label={label}>
          {list.map((c, i) => {
            const internal = !!c.personId;
            const nameError = errorText(errors[`[${i}].name`]);
            const orcidError = errorText(errors[`[${i}].orcid`]);
            const orcidLive = c.orcid && c.orcid.trim() && !isValidOrcid(c.orcid) ? errorText("invalid_orcid") : undefined;
            const isOwner = !!ctx.ownerPersonId && c.personId === ctx.ownerPersonId;
            return (
              <li
                key={`${i}-${c.personId ?? c.name}`}
                className={cn(
                  "flex flex-col gap-3 rounded-md border bg-surface p-3 sm:flex-row sm:items-start sm:gap-2",
                  isOwner ? "border-accent/40" : "border-border",
                )}
              >
                <div className="grid min-w-0 flex-1 gap-3 md:grid-cols-[minmax(0,1fr)_14rem]">
                  <div className="flex flex-col gap-1">
                    <Label htmlFor={`${id}-${i}-name`} className={fieldLabel}>
                      {t("contributorNameLabel")}
                    </Label>
                    <div className="flex items-center gap-2">
                      <span
                        className="flex size-7 shrink-0 items-center justify-center rounded-full bg-surface-2 text-xs font-semibold tabular-nums"
                        aria-label={t("authorPosition", { position: i + 1 })}
                      >
                        {i + 1}
                      </span>
                      <ContributorAvatar personId={c.personId} />
                      <Input
                        id={`${id}-${i}-name`}
                        value={c.name}
                        disabled={disabled}
                        aria-invalid={nameError ? true : undefined}
                        placeholder={t("contributorNamePlaceholder")}
                        onChange={(e) => update(i, { name: e.target.value })}
                      />
                    </div>
                    <div className="flex flex-wrap items-center gap-1.5 pt-1 ps-[5.25rem]">
                      <Badge variant={internal ? "accent" : "outline"}>{internal ? t("colleague") : t("external")}</Badge>
                      {isOwner ? <Badge variant="success">{t("thisPerson")}</Badge> : null}
                    </div>
                    <InlineError>{nameError}</InlineError>
                  </div>
                  <div className="flex flex-col gap-1">
                    <Label htmlFor={`${id}-${i}-orcid`} className={fieldLabel}>
                      {t("orcidOptional")}
                    </Label>
                    <Input
                      id={`${id}-${i}-orcid`}
                      value={c.orcid ?? ""}
                      disabled={disabled}
                      spellCheck={false}
                      placeholder="0000-0000-0000-0000"
                      aria-invalid={orcidError || orcidLive ? true : undefined}
                      className="font-mono text-sm"
                      onChange={(e) => update(i, { orcid: e.target.value })}
                      onBlur={() => c.orcid && update(i, { orcid: normalizeOrcid(c.orcid) })}
                    />
                    <InlineError>{orcidError ?? orcidLive}</InlineError>
                    <div className="flex items-center gap-2 pt-1">
                      <Checkbox
                        id={`${id}-${i}-corr`}
                        checked={!!c.corresponding}
                        disabled={disabled}
                        onCheckedChange={(v) => update(i, { corresponding: v === true })}
                      />
                      <Label htmlFor={`${id}-${i}-corr`} className="inline-flex items-center gap-1 text-xs">
                        <Mail className="size-3.5 text-muted" aria-hidden="true" />
                        {t("corresponding")}
                      </Label>
                    </div>
                  </div>
                </div>
                <div className="flex shrink-0 gap-1 self-end sm:mt-6 sm:self-start">
                  <Button
                    variant="ghost"
                    size="icon-sm"
                    disabled={disabled || i === 0}
                    aria-label={t("moveUp", { name: c.name || String(i + 1) })}
                    onClick={() => move(i, -1)}
                  >
                    <ArrowUp aria-hidden="true" />
                  </Button>
                  <Button
                    variant="ghost"
                    size="icon-sm"
                    disabled={disabled || i === list.length - 1}
                    aria-label={t("moveDown", { name: c.name || String(i + 1) })}
                    onClick={() => move(i, 1)}
                  >
                    <ArrowDown aria-hidden="true" />
                  </Button>
                  <Button
                    variant="ghost"
                    size="icon-sm"
                    disabled={disabled}
                    aria-label={t("removeContributor", { name: c.name || String(i + 1) })}
                    onClick={() => set(list.filter((_, j) => j !== i))}
                  >
                    <Trash2 aria-hidden="true" />
                  </Button>
                </div>
              </li>
            );
          })}
        </ol>
      ) : (
        <p className="rounded-md border border-dashed border-border px-3 py-4 text-center text-sm text-muted">{t("noContributors")}</p>
      )}

      {searching ? (
        <div className="flex flex-col gap-1.5 rounded-md border border-border bg-surface-2/50 p-3">
          <Label htmlFor={`${id}-search`}>{t("searchColleague")}</Label>
          <PersonSearch
            id={`${id}-search`}
            value={null}
            exclude={linkedIds}
            disabled={disabled}
            placeholder={t("searchColleaguePlaceholder")}
            onSelect={(p) => {
              if (p) set([...list, { name: p.displayName, personId: p.id }]);
              setSearching(false);
            }}
          />
          <Button variant="ghost" size="sm" className="self-start" onClick={() => setSearching(false)}>
            {t("cancelSearch")}
          </Button>
        </div>
      ) : null}

      <div className="flex flex-wrap gap-2">
        {ownerMissing && ctx.ownerName ? (
          <Button
            variant="secondary"
            size="sm"
            disabled={disabled}
            onClick={() => set([...list, { name: ctx.ownerName ?? "", personId: ctx.ownerPersonId }])}
          >
            <UserRound aria-hidden="true" />
            {t("addOwner", { name: ctx.ownerName })}
          </Button>
        ) : null}
        <Button variant="secondary" size="sm" disabled={disabled || searching} onClick={() => setSearching(true)}>
          <UserPlus aria-hidden="true" />
          {t("addColleague")}
        </Button>
        <Button variant="secondary" size="sm" disabled={disabled} onClick={() => set([...list, { name: "" }])}>
          <UsersRound aria-hidden="true" />
          {t("addExternal")}
        </Button>
      </div>
    </div>
  );
}
