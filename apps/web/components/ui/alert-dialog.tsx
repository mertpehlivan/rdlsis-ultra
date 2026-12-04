"use client";

import * as AlertDialogPrimitive from "@radix-ui/react-alert-dialog";
import { AlertTriangle } from "lucide-react";
import { useTranslations } from "next-intl";
import { useId, useState, type ReactNode } from "react";
import { useProblemMessage } from "@/lib/use-messages";
import { LIMITS } from "@/lib/validation-keys";
import { cn } from "@/lib/utils";
import { Button } from "./button";
import { Callout } from "./callout";
import { Textarea } from "./input";
import { Label } from "./label";
import { useReturnFocus } from "./return-focus";

export interface ConfirmDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: ReactNode;
  description: ReactNode;
  confirmLabel: ReactNode;
  /** Destructive styling (red confirm button, warning icon). */
  destructive?: boolean;
  /** Requires a typed justification which is passed to onConfirm and written to the audit log. */
  requireReason?: boolean;
  /** Extra controls rendered between the description and the reason field. */
  children?: ReactNode;
  /** Resolve to close; throw to keep the dialog open and show the translated problem. */
  onConfirm: (reason: string) => Promise<void>;
  confirmDisabled?: boolean;
}

/**
 * Confirmation for consequential actions (never window.confirm). With `requireReason`,
 * the confirm button stays disabled until a reason of LIMITS.reasonMin characters is typed.
 */
export function ConfirmDialog({
  open,
  onOpenChange,
  title,
  description,
  confirmLabel,
  destructive = false,
  requireReason = false,
  children,
  onConfirm,
  confirmDisabled,
}: ConfirmDialogProps) {
  const t = useTranslations("ui");
  const tc = useTranslations("common");
  const problem = useProblemMessage();
  const reasonId = useId();
  const [reason, setReason] = useState("");
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const reasonOk = !requireReason || reason.trim().length >= LIMITS.reasonMin;
  const focus = useReturnFocus();

  const change = (next: boolean) => {
    if (pending) return;
    if (!next) {
      setReason("");
      setError(null);
    }
    onOpenChange(next);
  };

  const confirm = async () => {
    setPending(true);
    setError(null);
    try {
      await onConfirm(reason.trim());
      setReason("");
      onOpenChange(false);
    } catch (e) {
      setError(problem(e));
    } finally {
      setPending(false);
    }
  };

  return (
    <AlertDialogPrimitive.Root open={open} onOpenChange={change}>
      <AlertDialogPrimitive.Portal>
        <AlertDialogPrimitive.Overlay className="fixed inset-0 z-40 bg-overlay animate-fade-in" />
        <AlertDialogPrimitive.Content
          onOpenAutoFocus={focus.onOpenAutoFocus}
          onCloseAutoFocus={focus.onCloseAutoFocus}
          className="fixed top-1/2 left-1/2 z-50 w-[calc(100vw-2rem)] max-w-md -translate-x-1/2 -translate-y-1/2 rounded-lg border border-border bg-surface p-6 text-fg shadow-overlay animate-fade-in">
          <div className="flex gap-4">
            {destructive ? (
              <span className="flex size-10 shrink-0 items-center justify-center rounded-full bg-danger-soft text-danger">
                <AlertTriangle className="size-5" aria-hidden="true" />
              </span>
            ) : null}
            <div className="flex min-w-0 flex-1 flex-col gap-2">
              <AlertDialogPrimitive.Title className="font-serif text-lg font-semibold">{title}</AlertDialogPrimitive.Title>
              <AlertDialogPrimitive.Description className="text-sm text-muted">{description}</AlertDialogPrimitive.Description>
            </div>
          </div>
          <div className={cn("mt-4 flex flex-col gap-4", !children && !requireReason && "hidden")}>
            {children}
            {requireReason ? (
              <div className="flex flex-col gap-1.5">
                <Label htmlFor={reasonId} required>
                  {t("reasonLabel")}
                </Label>
                <Textarea
                  id={reasonId}
                  value={reason}
                  onChange={(e) => setReason(e.target.value)}
                  aria-describedby={`${reasonId}-hint`}
                  aria-required
                  rows={3}
                />
                <p id={`${reasonId}-hint`} className="text-xs text-muted">
                  {t("reasonHint")}
                </p>
              </div>
            ) : null}
          </div>
          {error ? (
            <Callout variant="danger" className="mt-4">
              {error}
            </Callout>
          ) : null}
          <div className="mt-6 flex flex-col-reverse gap-2 sm:flex-row sm:justify-end">
            <AlertDialogPrimitive.Cancel asChild>
              <Button variant="secondary" disabled={pending}>
                {tc("cancel")}
              </Button>
            </AlertDialogPrimitive.Cancel>
            <Button
              variant={destructive ? "danger" : "primary"}
              onClick={confirm}
              loading={pending}
              disabled={!reasonOk || confirmDisabled}
            >
              {confirmLabel}
            </Button>
          </div>
        </AlertDialogPrimitive.Content>
      </AlertDialogPrimitive.Portal>
    </AlertDialogPrimitive.Root>
  );
}
