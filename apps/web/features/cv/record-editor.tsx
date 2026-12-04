"use client";

import { useQuery } from "@tanstack/react-query";
import { UserPlus } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useId, useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Dialog, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "@/components/ui/toast";
import {
  cleanData,
  DynamicForm,
  initialValues,
  isFixed,
  serverFieldErrors,
  validateData,
  type ErrorMap,
  type FormData,
} from "@/features/records/dynamic-form";
import { useFieldErrorText } from "@/features/records/dynamic-form/shared";
import { isApiError } from "@/lib/api/errors";
import { formsApi, publicationsApi, recordsApi } from "@/lib/api/endpoints";
import type { ClaimOutcome, FieldDef, Provenance, RecordTypeView, Uuid } from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { useProblemMessage } from "@/lib/use-messages";

export type EditorState =
  | {
      mode: "create";
      type: RecordTypeView;
      /** Values preset by a legacy-category shortcut (katalog §2.2), e.g. {retracted: true}. */
      preset?: Record<string, unknown> | null;
      /** Section opened and highlighted (e.g. "retraction"). */
      openSection?: string | null;
    }
  | {
      mode: "edit";
      type: RecordTypeView;
      id: Uuid;
      version: number;
      data: Record<string, unknown>;
      provenance?: Record<string, Provenance> | null;
    }
  | null;

export interface Owner {
  personId: Uuid;
  name: string;
}

function initialData(fields: FieldDef[], owner: Owner, preset: Record<string, unknown> | null | undefined): FormData {
  // Field defaults first (katalog §6.1), then the shortcut's presets for the fields this form has.
  const out: FormData = initialValues(fields);
  const keys = new Set(fields.map((f) => f.key));
  for (const [k, v] of Object.entries(preset ?? {})) if (keys.has(k)) out[k] = v;
  for (const f of fields) {
    // New records start with the CV owner in their author / participant list (the server requires it).
    if (f.type === "contributors" && f.core) out[f.key] = [{ name: owner.name, personId: owner.personId }];
  }
  return out;
}

/** Create / edit a CV record with the published form of its type (the same renderer as the preview). */
export function RecordEditorDialog({
  state,
  owner,
  onClose,
  onSaved,
}: {
  state: EditorState;
  owner: Owner;
  onClose: () => void;
  onSaved: () => Promise<void>;
}) {
  const t = useTranslations("cv");
  const locale = useLocale();
  const typeName = state ? resolveText(state.type.name, locale) || state.type.code : "";
  return (
    <Dialog open={!!state} onOpenChange={(o) => !o && onClose()}>
      {state ? (
        <DialogContent
          size="xl"
          title={state.mode === "create" ? t("newRecord", { type: typeName }) : t("editRecord", { type: typeName })}
          description={t("editorHint")}
        >
          <EditorBody key={state.mode === "edit" ? state.id : state.type.code} state={state} owner={owner} onClose={onClose} onSaved={onSaved} />
        </DialogContent>
      ) : null}
    </Dialog>
  );
}

function EditorBody({
  state,
  owner,
  onClose,
  onSaved,
}: {
  state: NonNullable<EditorState>;
  owner: Owner;
  onClose: () => void;
  onSaved: () => Promise<void>;
}) {
  const t = useTranslations("cv");
  const tc = useTranslations("common");
  const td = useTranslations("dynamicForm");
  const locale = useLocale();
  const problem = useProblemMessage();
  const errorText = useFieldErrorText();
  const code = state.type.code;
  const form = useQuery({ queryKey: ["forms", "published", code], queryFn: () => formsApi.published(code), staleTime: 5 * 60_000 });
  const [data, setData] = useState<FormData | null>(state.mode === "edit" ? state.data : null);
  const [errors, setErrors] = useState<ErrorMap>({});
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const [duplicate, setDuplicate] = useState<Duplicate | null>(null);
  const isPublication = state.type.coreKind === "PUBLICATION";

  if (form.isPending) {
    return (
      <div className="flex flex-col gap-4" aria-busy="true">
        <Skeleton className="h-10 w-full" />
        <Skeleton className="h-24 w-full" />
        <Skeleton className="h-10 w-2/3" />
      </div>
    );
  }
  if (form.isError) return <Callout variant="danger">{problem(form.error)}</Callout>;
  const schema = form.data.schema;
  const value = data ?? initialData(schema.fields, owner, state.mode === "create" ? state.preset : null);
  // Errors on fields the user cannot see (fixed values, e.g. fixed_value_mismatch) are listed above the form.
  const fixedErrors = schema.fields
    .filter((f) => isFixed(f) && errors[f.key])
    .map((f) => ({ key: f.key, label: resolveText(f.label, locale) || f.key, code: errors[f.key] }));

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const clientErrors = validateData(schema.fields, value);
    setErrors(clientErrors);
    if (Object.keys(clientErrors).length > 0) {
      setError(t("fixErrors"));
      return;
    }
    setPending(true);
    setError(null);
    const payload = cleanData(schema.fields, value);
    try {
      if (state.mode === "create") {
        if (isPublication) await publicationsApi.create(owner.personId, code, payload);
        else await recordsApi.create(owner.personId, code, payload);
      } else if (isPublication) {
        await publicationsApi.update(owner.personId, state.id, state.version, payload);
      } else {
        await recordsApi.update(owner.personId, state.id, state.version, payload);
      }
      toast.success(state.mode === "create" ? t("created") : t("updated"));
      await onSaved();
      onClose();
    } catch (err) {
      if (isApiError(err) && (err.code === "duplicate_publication" || err.code === "duplicate_record")) {
        // H1: ids only for records the caller may read; otherwise a join request by identifier / number.
        const str = (v: unknown) => (typeof v === "string" && v ? v : null);
        const numberField = schema.fields.find((f) => f.core === "grant_number" || f.core === "registration_number");
        const number = numberField ? str(payload[numberField.key]) : null;
        setDuplicate({
          id: str(err.body.existingId),
          publicId: str(err.body.existingPublicId),
          scheme: str(err.body.scheme),
          value: str(err.body.value),
          number,
        });
        setError(null);
        return;
      }
      const mapped = serverFieldErrors(err);
      if (mapped) setErrors(mapped);
      setError(problem(err));
    } finally {
      setPending(false);
    }
  };

  if (duplicate !== null) {
    return (
      <ClaimPanel
        duplicate={duplicate}
        isPublication={isPublication}
        owner={owner}
        onBack={() => setDuplicate(null)}
        onDone={async () => {
          await onSaved();
          onClose();
        }}
      />
    );
  }

  return (
    <form onSubmit={submit} noValidate className="flex flex-col gap-6">
      {error ? <Callout variant="danger">{error}</Callout> : null}
      {fixedErrors.length > 0 ? (
        <Callout variant="warning" title={td("fixedFieldErrors")}>
          <ul className="list-disc ps-5">
            {fixedErrors.map((e) => (
              <li key={e.key}>
                {e.label}: {errorText(e.code)}
              </li>
            ))}
          </ul>
        </Callout>
      ) : null}
      <DynamicForm
        schema={schema}
        value={value}
        onChange={setData}
        errors={errors}
        focusSection={state.mode === "create" ? state.openSection : null}
        focusNote={state.mode === "create" && state.openSection === "retraction" ? t("retractionSection") : null}
        context={{ ownerPersonId: owner.personId, ownerName: owner.name, provenance: state.mode === "edit" ? state.provenance : null }}
      />
      <DialogFooter className="sticky bottom-0 bg-surface">
        <Button variant="secondary" onClick={onClose}>
          {tc("cancel")}
        </Button>
        <Button type="submit" loading={pending}>
          {tc("save")}
        </Button>
      </DialogFooter>
    </form>
  );
}

interface Duplicate {
  /** Present only when the caller may read the existing record. */
  id: string | null;
  publicId: string | null;
  /** Identifier of a hidden publication (duplicate_publication without id). */
  scheme: string | null;
  value: string | null;
  /** Grant / registration number of a hidden shared record (taken from the submitted form). */
  number: string | null;
}

/**
 * The work is already recorded (same DOI / grant / registration number). Instead of a duplicate, the person
 * joins the existing record (H1): a readable record is claimed at a position — added at once when the slot
 * matches their name or ORCID, otherwise as a join request; a record they cannot see can only be requested.
 */
function ClaimPanel({
  duplicate,
  isPublication,
  owner,
  onBack,
  onDone,
}: {
  duplicate: Duplicate;
  isPublication: boolean;
  owner: Owner;
  onBack: () => void;
  onDone: () => Promise<void>;
}) {
  const t = useTranslations("cv");
  const problem = useProblemMessage();
  const id = useId();
  const readable = duplicate.id !== null;
  const [position, setPosition] = useState(readable ? "1" : "");
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const positionOk = readable ? /^\d{1,4}$/.test(position) && Number(position) >= 1 : position === "" || (/^\d{1,4}$/.test(position) && Number(position) >= 1);
  const requestable = readable || (isPublication ? !!(duplicate.scheme && duplicate.value) : !!duplicate.number);

  const report = (outcome: ClaimOutcome) => {
    if (outcome.status === "CLAIMED") {
      toast.success(outcome.matchedBy ? t("claimedMatched", { basis: outcome.matchedBy }) : t("claimed"));
    } else {
      toast.success(t("claimPending"));
    }
  };

  const claim = async () => {
    if (!positionOk || !requestable) return;
    setPending(true);
    setError(null);
    const pos = position === "" ? null : Number(position);
    try {
      let outcome: ClaimOutcome;
      if (duplicate.id) {
        outcome = isPublication
          ? await publicationsApi.claim(owner.personId, duplicate.id, pos ?? 1)
          : await recordsApi.claim(owner.personId, duplicate.id, pos ?? 1);
      } else if (isPublication) {
        outcome = await publicationsApi.requestJoin(owner.personId, { scheme: duplicate.scheme, value: duplicate.value, position: pos });
      } else {
        outcome = await recordsApi.requestJoin(owner.personId, { number: duplicate.number, position: pos });
      }
      report(outcome);
      await onDone();
    } catch (err) {
      setError(problem(err));
    } finally {
      setPending(false);
    }
  };

  return (
    <div className="flex flex-col gap-5">
      <Callout variant="warning" title={isPublication ? t("duplicatePublicationTitle") : t("duplicateRecordTitle")}>
        {readable ? t("duplicateBody", { id: duplicate.publicId || "—" }) : t("duplicateHiddenBody")}
      </Callout>
      {error ? <Callout variant="danger">{error}</Callout> : null}
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={id} required={readable}>
          {isPublication ? t("authorPosition") : t("participantPosition")}
        </Label>
        <Input
          id={id}
          inputMode="numeric"
          value={position}
          onChange={(e) => setPosition(e.target.value)}
          className="w-28"
          aria-describedby={`${id}-hint`}
          aria-invalid={positionOk ? undefined : true}
        />
        <p id={`${id}-hint`} className="text-xs text-muted">
          {readable ? t("positionHint") : t("joinPositionHint")}
        </p>
      </div>
      <DialogFooter>
        <Button variant="secondary" onClick={onBack}>
          {t("backToForm")}
        </Button>
        <Button onClick={claim} loading={pending} disabled={!positionOk || !requestable}>
          <UserPlus aria-hidden="true" />
          {readable ? t("joinAsCoauthor") : t("requestToJoin")}
        </Button>
      </DialogFooter>
    </div>
  );
}
