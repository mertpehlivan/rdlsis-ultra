"use client";

import { useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Combobox } from "@/components/ui/combobox";
import { Dialog, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { FormField } from "@/components/ui/form-field";
import { Input } from "@/components/ui/input";
import { LocalizedTextInput } from "@/components/ui/localized-text-input";
import { Select } from "@/components/ui/select";
import { toast } from "@/components/ui/toast";
import { useRouter } from "@/i18n/navigation";
import { formsAdminApi } from "@/lib/api/endpoints";
import { CORE_KINDS, type CoreKind, type LocaleCode } from "@/lib/api/types";
import { fromLocalizedValue, toLocalizedValue } from "@/lib/localized";
import { useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { useGroupLabel } from "./labels";
import { useRecordGroups } from "./types-query";

const SUFFIX = /^[a-z0-9_]{2,80}$/;

export function CreateTypeDialog({
  open,
  onOpenChange,
  requiredLocales,
  groups,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  requiredLocales: readonly LocaleCode[];
  groups: readonly string[];
}) {
  const t = useTranslations("forms");
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      {open ? (
        <DialogContent size="lg" title={t("newType")} description={t("newTypeDescription")}>
          <CreateTypeForm requiredLocales={requiredLocales} groups={groups} onClose={() => onOpenChange(false)} />
        </DialogContent>
      ) : null}
    </Dialog>
  );
}

function CreateTypeForm({
  requiredLocales,
  groups,
  onClose,
}: {
  requiredLocales: readonly LocaleCode[];
  groups: readonly string[];
  onClose: () => void;
}) {
  const t = useTranslations("forms");
  const tk = useTranslations("forms.coreKind");
  const tc = useTranslations("common");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const groupLabel = useGroupLabel();
  const router = useRouter();
  const queryClient = useQueryClient();
  const [suffix, setSuffix] = useState("");
  const [kind, setKind] = useState<CoreKind>("ACTIVITY");
  const [group, setGroup] = useState<string | null>(null);
  const [customGroup, setCustomGroup] = useState("");
  const [name, setName] = useState(toLocalizedValue(null));
  const [description, setDescription] = useState(toLocalizedValue(null));
  const [sort, setSort] = useState("100");
  const [touched, setTouched] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const listed = useRecordGroups();
  const allGroups = [...new Set([...(listed.data ?? []).map((g) => g.code), ...groups])];
  const groupCode = (group ?? customGroup).trim();
  const suffixOk = SUFFIX.test(suffix);
  const groupOk = /^[a-z][a-z0-9_]{1,63}$/.test(groupCode);
  const missing = requiredLocales.filter((l) => !name[l].trim());

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setTouched(true);
    if (!suffixOk || !groupOk || missing.length > 0) return;
    setPending(true);
    setError(null);
    const desc = fromLocalizedValue(description);
    try {
      const created = await formsAdminApi.createType({
        code: `inst:${suffix}`,
        coreKind: kind,
        type: {
          groupCode,
          name: fromLocalizedValue(name),
          description: desc.tr || desc.en || desc.az ? desc : null,
          sortOrder: Number(sort) || 0,
          active: true,
          cardTemplate: null,
        },
      });
      toast.success(t("typeCreated"));
      await queryClient.invalidateQueries({ queryKey: ["forms", "types"] });
      onClose();
      router.push(`/panel/admin/forms/${encodeURIComponent(created.code)}`);
    } catch (err) {
      setError(problem(err));
    } finally {
      setPending(false);
    }
  };

  return (
    <form onSubmit={submit} noValidate className="flex flex-col gap-5">
      {error ? <Callout variant="danger">{error}</Callout> : null}
      <FormField label={t("typeCode")} hint={t("typeCodeHint")} error={touched && !suffixOk ? vm("invalid") : undefined} required>
        {(p) => (
          <div className="flex items-stretch">
            <span className="inline-flex items-center rounded-s-md border border-e-0 border-input bg-surface-2 px-3 font-mono text-sm text-muted">
              {"inst:"}
            </span>
            <Input
              {...p}
              value={suffix}
              onChange={(e) => setSuffix(e.target.value.toLowerCase())}
              spellCheck={false}
              className="rounded-s-none font-mono"
              maxLength={80}
            />
          </div>
        )}
      </FormField>
      <div className="grid gap-5 sm:grid-cols-2">
        <FormField label={t("coreKindLabel")} hint={t("coreKindHint")} required>
          {(p) => (
            <Select<CoreKind> {...p} value={kind} onValueChange={setKind} options={CORE_KINDS.map((k) => ({ value: k, label: tk(k) }))} />
          )}
        </FormField>
        <FormField label={t("groupLabel")} hint={t("groupHint")} error={touched && !groupOk ? vm("required") : undefined} required>
          {(p) => (
            <Combobox
              {...p}
              value={group}
              options={allGroups.map((g) => ({ value: g, label: groupLabel(g), description: g }))}
              onChange={(v) => setGroup(v)}
            />
          )}
        </FormField>
      </div>
      {group === null ? (
        <FormField label={t("customGroup")} hint={t("customGroupHint")}>
          {(p) => <Input {...p} value={customGroup} onChange={(e) => setCustomGroup(e.target.value.toLowerCase())} className="font-mono" />}
        </FormField>
      ) : null}
      <LocalizedTextInput
        label={t("typeName")}
        value={name}
        onChange={setName}
        required={requiredLocales}
        error={touched && missing.length > 0 ? vm("missingTranslations") : undefined}
        maxLength={200}
      />
      <LocalizedTextInput label={t("typeDescription")} value={description} onChange={setDescription} required={[]} multiline />
      <FormField label={t("sortOrder")}>
        {(p) => <Input {...p} value={sort} inputMode="numeric" className="max-w-32" onChange={(e) => setSort(e.target.value)} />}
      </FormField>
      <DialogFooter>
        <Button variant="secondary" onClick={onClose}>
          {tc("cancel")}
        </Button>
        <Button type="submit" loading={pending}>
          {tc("create")}
        </Button>
      </DialogFooter>
    </form>
  );
}
