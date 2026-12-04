import { cva, type VariantProps } from "class-variance-authority";
import { AlertCircle, CheckCircle2, Info, TriangleAlert } from "lucide-react";
import type { ComponentProps, ReactNode } from "react";
import { cn } from "@/lib/utils";

const calloutVariants = cva("flex gap-3 rounded-md border px-4 py-3 text-sm leading-6", {
  variants: {
    variant: {
      info: "border-border bg-surface-2 text-fg",
      accent: "border-accent/30 bg-accent-soft text-fg",
      success: "border-success/30 bg-success-soft text-fg",
      warning: "border-warning/40 bg-warning-soft text-fg",
      danger: "border-danger/30 bg-danger-soft text-fg",
    },
  },
  defaultVariants: { variant: "info" },
});

const icons = {
  info: Info,
  accent: Info,
  success: CheckCircle2,
  warning: TriangleAlert,
  danger: AlertCircle,
} as const;

const iconColor = {
  info: "text-muted",
  accent: "text-accent",
  success: "text-success",
  warning: "text-warning",
  danger: "text-danger",
} as const;

export interface CalloutProps extends Omit<ComponentProps<"div">, "title">, VariantProps<typeof calloutVariants> {
  title?: ReactNode;
  action?: ReactNode;
}

/** Inline status message. Danger callouts are announced (role="alert"). */
export function Callout({ variant, title, action, className, children, ...props }: CalloutProps) {
  const v = variant ?? "info";
  const Icon = icons[v];
  return (
    <div
      role={v === "danger" ? "alert" : undefined}
      className={cn(calloutVariants({ variant: v }), className)}
      {...props}
    >
      <Icon className={cn("mt-1 size-4 shrink-0", iconColor[v])} aria-hidden="true" />
      <div className="flex min-w-0 flex-1 flex-col gap-1 sm:flex-row sm:items-center sm:justify-between sm:gap-4">
        <div className="min-w-0">
          {title ? <p className="font-semibold">{title}</p> : null}
          {children ? <div className={cn(title && "text-muted")}>{children}</div> : null}
        </div>
        {action ? <div className="shrink-0">{action}</div> : null}
      </div>
    </div>
  );
}
