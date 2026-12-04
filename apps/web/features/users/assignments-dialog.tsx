"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CalendarX2, ShieldCheck } from "lucide-react";
import { useFormatter, useLocale, useTranslations } from "next-intl";
import { useId, useState } from "react";
import { Controller, useForm } from "react-hook-form";
import { z } from "@/lib/zod";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Dialog, DialogContent } from "@/components/ui/dialog";
import { EmptyState } from "@/components/ui/empty-state";
import { FormField } from "@/components/ui/form-field";
import { Input, Textarea } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "@/components/ui/toast";
import { UnitPicker } from "@/features/org/unit-picker";
import { useUnitNames } from "@/features/org/units";
import { accessApi } from "@/lib/api/endpoints";
import type { AdminUser, Role, RoleAssignment } from "@/lib/api/types";
import { resolveText } from "@/lib/localized";
import { applyServerFieldErrors, useProblemMessage, useValidationMessage } from "@/lib/use-messages";
import { shortId, todayIso } from "@/lib/utils";
import { optionalUuidField, reasonField, requiredText } from "@/lib/validation";

const schema = z
  .object({
    roleCode: requiredText(),
    validFrom: requiredText(),
    validTo: z.string(),
    scopeUnitId: optionalUuidField(),
    reason: reasonField(),
  })
  .refine((v) => !v.validTo || v.validTo >= v.validFrom, { path: ["validTo"], message: "dateOrder" });
type Values = z.input<typeof schema>;

type AssignmentState = "active" | "ended" | "scheduled";

function stateOf(a: RoleAssignment, today: string): AssignmentState {
  if (a.validFrom > today) return "scheduled";
  if (a.validTo && a.validTo < today) return "ended";
  return "active";
}

const STATE_VARIANT = { active: "success", ended: "neutral", scheduled: "accent" } as const;

export function AssignmentsDialog({ user, onClose }: { user: AdminUser | null; onClose: () => void }) {
  const t = useTranslations("assignments");
  return (
    <Dialog open={!!user} onOpenChange={(o) => !o && onClose()}>
      {user ? (
        <DialogContent size="xl" title={t("title")} description={t("description", { name: user.displayName })}>
          <AssignmentsPanel user={user} />
        </DialogContent>
      ) : null}
    </Dialog>
  );
}

function AssignmentsPanel({ user }: { user: AdminUser }) {
  const t = useTranslations("assignments");
  const format = useFormatter();
  const locale = useLocale();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const key = ["admin", "assignments", user.id] as const;
  const assignments = useQuery({ queryKey: key, queryFn: () => accessApi.assignments(user.id) });
  const roles = useQuery({ queryKey: ["admin", "roles"], queryFn: accessApi.roles, staleTime: 5 * 60_000 });
  const [ending, setEnding] = useState<RoleAssignment | null>(null);
  const [lastDay, setLastDay] = useState(todayIso);
  const lastDayId = useId();
  const today = todayIso();
  const { path: unitPath } = useUnitNames();

  const roleName = (code: string) => {
    const role = roles.data?.find((r: Role) => r.code === code);
    return role ? resolveText(role.name, locale) || code : code;
  };
  const date = (iso: string) => format.dateTime(new Date(`${iso}T00:00:00`), { dateStyle: "medium" });

  return (
    <div className="flex flex-col gap-8">
      {assignments.isError ? <Callout variant="danger">{problem(assignments.error)}</Callout> : null}
      {assignments.isPending ? (
        <div className="flex flex-col gap-2">
          <Skeleton className="h-12 w-full" />
          <Skeleton className="h-12 w-full" />
        </div>
      ) : assignments.data && assignments.data.length === 0 ? (
        <EmptyState icon={ShieldCheck} title={t("empty")} className="py-6" />
      ) : (
        <ul className="flex flex-col divide-y divide-border rounded-md border border-border">
          {assignments.data?.map((a) => {
            const state = stateOf(a, today);
            return (
              <li key={a.id} className="flex flex-col gap-2 p-4 sm:flex-row sm:items-start sm:justify-between">
                <div className="flex min-w-0 flex-col gap-1">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="font-medium">{roleName(a.roleCode)}</span>
                    <Badge variant={STATE_VARIANT[state]}>{t(`state.${state}`)}</Badge>
                    <Badge variant="outline">{t(`sources.${a.source}`)}</Badge>
                  </div>
                  <p className="text-sm text-muted">
                    {t("scope")}
                    {": "}
                    {a.scopeUnitId ? <span title={a.scopeUnitId}>{unitPath(a.scopeUnitId) || shortId(a.scopeUnitId)}</span> : t("institutionWide")}
                    {" · "}
                    {date(a.validFrom)}
                    {" – "}
                    {a.validTo ? date(a.validTo) : t("openEnded")}
                  </p>
                  {a.reason ? (
                    <p className="text-sm">
                      <span className="text-muted">{t("reason")}</span>
                      {": "}
                      {a.reason}
                    </p>
                  ) : null}
                </div>
                {state !== "ended" ? (
                  <Button
                    variant="secondary"
                    size="sm"
                    onClick={() => {
                      setLastDay(today);
                      setEnding(a);
                    }}
                  >
                    <CalendarX2 aria-hidden="true" />
                    {t("end")}
                  </Button>
                ) : null}
              </li>
            );
          })}
        </ul>
      )}

      <AddAssignmentForm userId={user.id} roles={roles.data ?? []} rolesLoading={roles.isPending} />

      <ConfirmDialog
        open={!!ending}
        onOpenChange={(o) => !o && setEnding(null)}
        title={t("endTitle")}
        description={ending ? t("endDescription", { role: roleName(ending.roleCode) }) : ""}
        confirmLabel={t("end")}
        destructive
        requireReason
        confirmDisabled={!lastDay}
        onConfirm={async (reason) => {
          if (!ending) return;
          await accessApi.endAssignment(ending.id, lastDay, reason);
          toast.success(t("ended"));
          await queryClient.invalidateQueries({ queryKey: key });
        }}
      >
        <div className="flex flex-col gap-1.5">
          <Label htmlFor={lastDayId} required>
            {t("lastDay")}
          </Label>
          <Input id={lastDayId} type="date" value={lastDay} onChange={(e) => setLastDay(e.target.value)} />
        </div>
      </ConfirmDialog>
    </div>
  );
}

function AddAssignmentForm({ userId, roles, rolesLoading }: { userId: string; roles: Role[]; rolesLoading: boolean }) {
  const t = useTranslations("assignments");
  const locale = useLocale();
  const vm = useValidationMessage();
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const [error, setError] = useState<string | null>(null);
  const defaults: Values = { roleCode: "", validFrom: todayIso(), validTo: "", scopeUnitId: "", reason: "" };
  const {
    register,
    control,
    handleSubmit,
    reset,
    setError: setFieldError,
    formState: { errors },
  } = useForm<Values, unknown, z.output<typeof schema>>({ resolver: zodResolver(schema), defaultValues: defaults });

  const mutation = useMutation({
    mutationFn: (v: z.output<typeof schema>) =>
      accessApi.assign({
        userId,
        roleCode: v.roleCode,
        validFrom: v.validFrom,
        validTo: v.validTo || null,
        scopeUnitId: v.scopeUnitId || null,
        reason: v.reason,
      }),
    onSuccess: (created) => {
      toast.success(t("assigned"));
      reset(defaults);
      queryClient.setQueryData<RoleAssignment[]>(["admin", "assignments", userId], (list) =>
        list ? [...list.filter((a) => a.id !== created.id), created] : list,
      );
      void queryClient.invalidateQueries({ queryKey: ["admin", "assignments", userId] });
    },
  });

  const onSubmit = handleSubmit(async (v) => {
    setError(null);
    try {
      await mutation.mutateAsync(v);
    } catch (e) {
      setError(problem(e));
      applyServerFieldErrors(e, setFieldError, {
        roleCode: "roleCode",
        validFrom: "validFrom",
        reason: "reason",
      });
    }
  });

  const options = roles.map((r) => ({ value: r.code, label: resolveText(r.name, locale) || r.code }));

  return (
    <form onSubmit={onSubmit} noValidate className="flex flex-col gap-5 rounded-md border border-border bg-surface-2/50 p-4 sm:p-5">
      <h3 className="font-serif text-base font-semibold">{t("addTitle")}</h3>
      {error ? <Callout variant="danger">{error}</Callout> : null}
      <div className="grid gap-5 sm:grid-cols-2">
        <FormField label={t("role")} error={vm(errors.roleCode?.message)} required>
          {(p) => (
            <Controller
              control={control}
              name="roleCode"
              render={({ field }) => (
                <Select {...p} value={field.value || undefined} onValueChange={field.onChange} options={options} disabled={rolesLoading} />
              )}
            />
          )}
        </FormField>
        <FormField label={t("scopeUnitId")} hint={t("scopeUnitIdHint")} error={vm(errors.scopeUnitId?.message)}>
          {(p) => (
            <Controller
              control={control}
              name="scopeUnitId"
              render={({ field }) => (
                <UnitPicker {...p} value={field.value || null} onChange={(v) => field.onChange(v ?? "")} placeholder={t("institutionWide")} />
              )}
            />
          )}
        </FormField>
        <FormField label={t("validFrom")} error={vm(errors.validFrom?.message)} required>
          {(p) => <Input {...p} {...register("validFrom")} type="date" />}
        </FormField>
        <FormField label={t("validTo")} error={vm(errors.validTo?.message)}>
          {(p) => <Input {...p} {...register("validTo")} type="date" />}
        </FormField>
      </div>
      <FormField label={t("reason")} error={vm(errors.reason?.message)} required>
        {(p) => <Textarea {...p} {...register("reason")} rows={2} />}
      </FormField>
      <div>
        <Button type="submit" loading={mutation.isPending}>
          {t("assign")}
        </Button>
      </div>
    </form>
  );
}
