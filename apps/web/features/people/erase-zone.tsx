"use client";

import { ShieldAlert } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { toast } from "@/components/ui/toast";
import { peopleApi } from "@/lib/api/endpoints";
import type { PersonDetail } from "@/lib/api/types";
import { useRefreshPerson } from "./person-query";

const normalise = (s: string) => s.trim().replace(/\s+/g, " ").toLocaleLowerCase();

/** KVKK / GDPR erasure: irreversible; needs a typed justification and the person's full name. */
export function EraseZone({ person }: { person: PersonDetail }) {
  const t = useTranslations("people");
  const refresh = useRefreshPerson(person.id);
  const nameId = useId();
  const [open, setOpen] = useState(false);
  const [typed, setTyped] = useState("");
  const fullName = `${person.givenName} ${person.familyName}`;
  const matches = normalise(typed) === normalise(fullName);

  return (
    <section
      aria-labelledby={`${nameId}-title`}
      className="flex flex-col gap-4 rounded-lg border border-danger/40 bg-danger-soft/40 p-5 sm:flex-row sm:items-center sm:justify-between"
    >
      <div className="flex items-start gap-3">
        <ShieldAlert className="mt-0.5 size-5 shrink-0 text-danger" aria-hidden="true" />
        <div className="flex flex-col gap-1">
          <h2 id={`${nameId}-title`} className="font-serif text-lg font-semibold">
            {t("eraseTitle")}
          </h2>
          <p className="max-w-2xl text-sm text-muted">{t("eraseBody")}</p>
        </div>
      </div>
      <Button variant="danger" onClick={() => setOpen(true)}>
        {t("eraseAction")}
      </Button>
      <ConfirmDialog
        open={open}
        onOpenChange={(o) => {
          setOpen(o);
          if (!o) setTyped("");
        }}
        title={t("eraseConfirmTitle")}
        description={t("eraseConfirmDescription", { name: fullName })}
        confirmLabel={t("eraseAction")}
        destructive
        requireReason
        confirmDisabled={!matches}
        onConfirm={async (reason) => {
          await peopleApi.erase(person.id, reason);
          toast.success(t("erased"));
          setTyped("");
          await refresh();
        }}
      >
        <div className="flex flex-col gap-1.5">
          <Label htmlFor={nameId} required>
            {t("eraseTypeName", { name: fullName })}
          </Label>
          <Input id={nameId} value={typed} onChange={(e) => setTyped(e.target.value)} autoComplete="off" spellCheck={false} />
        </div>
      </ConfirmDialog>
    </section>
  );
}
