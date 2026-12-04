"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { LifeBuoy, Plus } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState, type FormEvent } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { DataTable, type Column } from "@/components/ui/data-table";
import { Dialog, DialogContent, DialogFooter } from "@/components/ui/dialog";
import { EmptyState } from "@/components/ui/empty-state";
import { FormField } from "@/components/ui/form-field";
import { Input, Textarea } from "@/components/ui/input";
import { toast } from "@/components/ui/toast";
import { RefSelect, useRefLabel } from "@/features/reference/ref-options";
import { Link, useRouter } from "@/i18n/navigation";
import { supportApi } from "@/lib/api/endpoints";
import type { TicketRow } from "@/lib/api/ops-types";
import { useInstant } from "@/lib/use-format";
import { useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { SUPPORT_KEY, TicketStatusBadge } from "./support-shared";

const SIZE = 20;

/** The signed-in user's own support requests. */
export function MyTickets() {
  const t = useTranslations("support");
  const problem = useProblemMessage();
  const instant = useInstant();
  const categoryLabel = useRefLabel("support_category");
  const [page, setPage] = useState(0);
  const [creating, setCreating] = useState(false);
  const list = useQuery({ queryKey: [...SUPPORT_KEY, "mine", page], queryFn: () => supportApi.list(page, SIZE) });

  const columns: Column<TicketRow>[] = [
    {
      id: "subject",
      header: t("colSubject"),
      cell: (r) => (
        <div className="flex min-w-0 flex-col gap-0.5">
          <Link href={`/panel/support/${r.id}`} className="font-medium text-accent hover:underline">
            {r.subject}
          </Link>
          <span className="font-mono text-xs text-muted">{r.reference}</span>
        </div>
      ),
    },
    { id: "category", header: t("colCategory"), hideBelow: "md", cell: (r) => categoryLabel(r.categoryCode) },
    { id: "status", header: t("colStatus"), cell: (r) => <TicketStatusBadge status={r.status} /> },
    {
      id: "updated",
      header: t("colUpdated"),
      hideBelow: "sm",
      sortValue: (r) => r.updatedAt ?? r.createdAt,
      cell: (r) => <span className="whitespace-nowrap">{instant(r.updatedAt ?? r.createdAt)}</span>,
    },
  ];

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <p className="text-sm text-muted">{t("myTicketsLead")}</p>
        <Button onClick={() => setCreating(true)}>
          <Plus aria-hidden="true" />
          {t("newTicket")}
        </Button>
      </div>
      {list.isError ? <Callout variant="danger">{problem(list.error)}</Callout> : null}
      <DataTable
        caption={t("myTicketsCaption")}
        columns={columns}
        rows={list.data?.items}
        getRowId={(r) => r.id}
        loading={list.isPending}
        empty={
          <EmptyState
            icon={LifeBuoy}
            title={t("noTickets")}
            description={t("noTicketsBody")}
            action={
              <Button variant="secondary" onClick={() => setCreating(true)}>
                {t("newTicket")}
              </Button>
            }
          />
        }
        pagination={list.data ? { page, size: SIZE, total: list.data.total, onPageChange: setPage } : undefined}
      />
      <NewTicketDialog open={creating} onOpenChange={setCreating} />
    </div>
  );
}

function NewTicketDialog({ open, onOpenChange }: { open: boolean; onOpenChange: (open: boolean) => void }) {
  const t = useTranslations("support");
  const tc = useTranslations("common");
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const router = useRouter();
  const queryClient = useQueryClient();
  const [form, setForm] = useState({ categoryCode: "", subject: "", body: "" });
  const [touched, setTouched] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const valid = !!form.categoryCode && !!form.subject.trim() && !!form.body.trim();

  const reset = () => {
    setForm({ categoryCode: "", subject: "", body: "" });
    setTouched(false);
    setError(null);
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setTouched(true);
    if (!valid) return;
    setPending(true);
    setError(null);
    try {
      const created = await supportApi.create({ categoryCode: form.categoryCode, subject: form.subject.trim(), body: form.body.trim() });
      await queryClient.invalidateQueries({ queryKey: SUPPORT_KEY });
      toast.success(t("created", { reference: created.reference }));
      reset();
      onOpenChange(false);
      router.push(`/panel/support/${created.id}`);
    } catch (err) {
      setError(problem(err));
    } finally {
      setPending(false);
    }
  };

  return (
    <Dialog
      open={open}
      onOpenChange={(o) => {
        if (!o) reset();
        onOpenChange(o);
      }}
    >
      <DialogContent title={t("newTicketTitle")} description={t("newTicketDescription")} size="lg">
        <form onSubmit={submit} noValidate className="flex flex-col gap-5">
          {error ? <Callout variant="danger">{error}</Callout> : null}
          <FormField label={t("category")} required error={touched && !form.categoryCode ? vm("required") : undefined}>
            {(p) => (
              <RefSelect {...p} list="support_category" value={form.categoryCode || null} onChange={(v) => setForm({ ...form, categoryCode: v ?? "" })} />
            )}
          </FormField>
          <FormField label={t("subject")} required error={touched && !form.subject.trim() ? vm("required") : undefined}>
            {(p) => <Input {...p} maxLength={300} value={form.subject} onChange={(e) => setForm({ ...form, subject: e.target.value })} />}
          </FormField>
          <FormField label={t("message")} hint={t("messageHint")} required error={touched && !form.body.trim() ? vm("required") : undefined}>
            {(p) => <Textarea {...p} rows={8} maxLength={20000} value={form.body} onChange={(e) => setForm({ ...form, body: e.target.value })} />}
          </FormField>
          <DialogFooter>
            <Button variant="secondary" onClick={() => onOpenChange(false)}>
              {tc("cancel")}
            </Button>
            <Button type="submit" loading={pending}>
              {t("submitTicket")}
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
