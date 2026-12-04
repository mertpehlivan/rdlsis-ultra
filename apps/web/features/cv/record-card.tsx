"use client";

import {
  BadgeCheck,
  CircleDashed,
  Eye,
  Globe,
  Link2,
  Lock,
  MoreHorizontal,
  Pencil,
  Trash2,
  UserCheck,
  UserX,
} from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuRadioGroup,
  DropdownMenuRadioItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { useRefLabel } from "@/features/reference/ref-options";
import type { CvRecord, Publication, Uuid, Visibility } from "@/lib/api/types";
import { VISIBILITIES } from "@/lib/api/types";
import { cn } from "@/lib/utils";
import { isRetracted, publicationTitle, recordTitle, recordWhen } from "./content";

const VIS_ICON = { PUBLIC: Globe, INSTITUTION: Eye, PRIVATE: Lock } as const;

export interface CardActions {
  onEdit: () => void;
  onDelete: () => void;
  onVisibility: (v: Visibility) => void;
  onRelate?: () => void;
  onConfirm?: (accept: boolean) => void;
}

function VisibilityBadge({ value }: { value: Visibility }) {
  const t = useTranslations("cv.visibility");
  const Icon = VIS_ICON[value];
  return (
    <Badge variant={value === "PUBLIC" ? "outline" : "neutral"}>
      <Icon aria-hidden="true" />
      {t(value)}
    </Badge>
  );
}

function ActionsMenu({ name, visibility, actions }: { name: string; visibility: Visibility; actions: CardActions }) {
  const t = useTranslations("cv");
  const tv = useTranslations("cv.visibility");
  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <Button variant="ghost" size="icon-sm" aria-label={t("recordActions", { name })}>
          <MoreHorizontal aria-hidden="true" />
        </Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent className="min-w-56">
        <DropdownMenuItem onSelect={actions.onEdit}>
          <Pencil aria-hidden="true" />
          {t("edit")}
        </DropdownMenuItem>
        {actions.onRelate ? (
          <DropdownMenuItem onSelect={actions.onRelate}>
            <Link2 aria-hidden="true" />
            {t("relate")}
          </DropdownMenuItem>
        ) : null}
        <DropdownMenuSeparator />
        <DropdownMenuLabel>{t("visibilityLabel")}</DropdownMenuLabel>
        <DropdownMenuRadioGroup value={visibility} onValueChange={(v) => actions.onVisibility(v as Visibility)}>
          {VISIBILITIES.map((v) => (
            <DropdownMenuRadioItem key={v} value={v}>
              {tv(v)}
            </DropdownMenuRadioItem>
          ))}
        </DropdownMenuRadioGroup>
        <DropdownMenuSeparator />
        <DropdownMenuItem destructive onSelect={actions.onDelete}>
          <Trash2 aria-hidden="true" />
          {t("remove")}
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}

/** Pending co-authorship: someone else listed this person as a colleague author. */
function ConfirmStrip({ onConfirm }: { onConfirm: (accept: boolean) => void }) {
  const t = useTranslations("cv");
  return (
    <div className="flex flex-col gap-2 rounded-md border border-accent/30 bg-accent-soft px-3 py-2 text-sm sm:flex-row sm:items-center sm:justify-between">
      <span>{t("confirmPrompt")}</span>
      <div className="flex gap-2">
        <Button size="sm" onClick={() => onConfirm(true)}>
          <UserCheck aria-hidden="true" />
          {t("confirmYes")}
        </Button>
        <Button size="sm" variant="secondary" onClick={() => onConfirm(false)}>
          <UserX aria-hidden="true" />
          {t("confirmNo")}
        </Button>
      </div>
    </div>
  );
}

export function PublicationCard({
  pub,
  personId,
  allPublications,
  actions,
}: {
  pub: Publication;
  personId: Uuid;
  allPublications: Publication[];
  actions: CardActions;
}) {
  const t = useTranslations("cv");
  const tr = useTranslations("cv.relationKind");
  const locale = useLocale();
  const typeLabel = useRefLabel("publication_type");
  const title = publicationTitle(pub, locale);
  const mine = pub.contributors.find((c) => c.personId === personId);
  const doi = pub.identifiers.find((i) => i.scheme === "doi")?.value;
  const provenanceSources = new Set(Object.values(pub.provenance ?? {}));
  const titleOf = (id: Uuid) => {
    const other = allPublications.find((p) => p.id === id);
    return other ? publicationTitle(other, locale).text : id.slice(0, 8);
  };

  return (
    <li className="flex flex-col gap-3 px-4 py-4 sm:px-5">
      <div className="flex items-start justify-between gap-3">
        <div className="flex min-w-0 flex-col gap-1.5">
          <p className={cn("font-serif text-base leading-snug font-semibold", isRetracted(pub) && "line-through decoration-danger/60")} lang={title.lang}>
            {title.text}
          </p>
          <ol className="flex flex-wrap gap-x-1 text-sm text-muted" aria-label={t("authors")}>
            {pub.contributors.map((c, i) => (
              <li key={`${c.position}-${c.name}`} className={cn(c.personId === personId && "font-medium text-fg")}>
                {c.name}
                {c.personId ? (
                  c.confirmed ? (
                    <BadgeCheck className="ms-0.5 inline size-3.5 text-success" aria-label={t("confirmedColleague")} role="img" />
                  ) : (
                    <CircleDashed className="ms-0.5 inline size-3.5 text-muted" aria-label={t("unconfirmedColleague")} role="img" />
                  )
                ) : null}
                {c.corresponding ? <sup aria-label={t("correspondingAuthor")}>{"*"}</sup> : null}
                {i < pub.contributors.length - 1 ? "," : ""}
              </li>
            ))}
          </ol>
          <p className="text-sm text-muted">
            {[pub.venue, pub.year].filter(Boolean).join(" · ")}
            {doi ? (
              <>
                {" · "}
                <a href={`https://doi.org/${doi}`} target="_blank" rel="noreferrer noopener" className="font-mono text-xs text-accent hover:underline">
                  {doi}
                </a>
              </>
            ) : null}
          </p>
          <div className="flex flex-wrap items-center gap-1.5">
            {pub.publicationType ? <Badge variant="accent">{typeLabel(pub.publicationType)}</Badge> : null}
            <VisibilityBadge value={pub.visibility} />
            {pub.source === "MAW" ? <Badge variant="outline">{t("fromSources")}</Badge> : null}
            {provenanceSources.has("ADMIN") ? <Badge variant="warning">{t("adminCorrected")}</Badge> : null}
            {isRetracted(pub) ? <Badge variant="danger">{t("retracted")}</Badge> : null}
          </div>
          {pub.relations.length > 0 ? (
            <ul className="flex flex-col gap-0.5 text-xs text-muted">
              {pub.relations.map((r) => (
                <li key={`${r.fromId}-${r.toId}-${r.kind}`} className="flex items-center gap-1">
                  <Link2 className="size-3" aria-hidden="true" />
                  {r.fromId === pub.id
                    ? t("relationOut", { kind: tr(r.kind), title: titleOf(r.toId) })
                    : t("relationIn", { kind: tr(r.kind), title: titleOf(r.fromId) })}
                </li>
              ))}
            </ul>
          ) : null}
        </div>
        <ActionsMenu name={title.text} visibility={pub.visibility} actions={actions} />
      </div>
      {mine && !mine.confirmed && actions.onConfirm ? <ConfirmStrip onConfirm={actions.onConfirm} /> : null}
    </li>
  );
}

export function RecordCard({ record, personId, actions }: { record: CvRecord; personId: Uuid; actions: CardActions }) {
  const t = useTranslations("cv");
  const locale = useLocale();
  const title = recordTitle(record, locale);
  const when = recordWhen(record, t("ongoing"));
  const mine = record.participants.find((c) => c.personId === personId);
  const others = record.participants.filter((p) => p.personId !== personId);
  return (
    <li className="flex flex-col gap-3 px-4 py-4 sm:px-5">
      <div className="flex items-start justify-between gap-3">
        <div className="flex min-w-0 flex-col gap-1.5">
          <p className="font-serif text-base leading-snug font-semibold" lang={title.lang}>
            {title.text}
          </p>
          {when ? <p className="text-sm text-muted">{when}</p> : null}
          {others.length > 0 ? (
            <p className="text-sm text-muted">{t("withParticipants", { names: others.map((p) => p.name).join(", ") })}</p>
          ) : null}
          <div className="flex flex-wrap items-center gap-1.5">
            <VisibilityBadge value={record.visibility} />
            {record.source !== "MANUAL" ? <Badge variant="outline">{record.source}</Badge> : null}
          </div>
        </div>
        <ActionsMenu name={title.text} visibility={record.visibility} actions={actions} />
      </div>
      {mine && !mine.confirmed && actions.onConfirm ? <ConfirmStrip onConfirm={actions.onConfirm} /> : null}
    </li>
  );
}

