import type { LucideIcon } from "lucide-react";
import type { ReactNode } from "react";
import { cn } from "@/lib/utils";

/** Bordered card of the public profile (rdl-sis look): icon tile, serif title, optional action on the right. */
export function ProfileCard({
  id,
  title,
  icon: Icon,
  action,
  children,
  className,
}: {
  id: string;
  title: ReactNode;
  icon: LucideIcon;
  action?: ReactNode;
  children: ReactNode;
  className?: string;
}) {
  return (
    <section
      aria-labelledby={id}
      className={cn(
        "flex min-w-0 flex-col gap-4 rounded-xl border border-border bg-surface p-5 shadow-card",
        className,
      )}
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex min-w-0 items-center gap-2.5">
          <span className="flex size-8 shrink-0 items-center justify-center rounded-lg bg-accent-soft text-accent">
            <Icon className="size-4" aria-hidden="true" />
          </span>
          <h2 id={id} className="font-serif text-base leading-snug font-bold">
            {title}
          </h2>
        </div>
        {action}
      </div>
      {children}
    </section>
  );
}

/** Plain card frame for sections that bring their own heading (CV parts). */
export function ProfilePanel({
  children,
  className,
}: {
  children: ReactNode;
  className?: string;
}) {
  return (
    <div
      className={cn(
        "rounded-xl border border-border bg-surface p-5 shadow-card",
        className,
      )}
    >
      {children}
    </div>
  );
}

/** Small statistic tile: value large, label in small capitals, optional hint. */
export function StatTile({
  icon: Icon,
  label,
  value,
  hint,
  className,
}: {
  icon?: LucideIcon;
  label: ReactNode;
  value: ReactNode;
  hint?: ReactNode;
  className?: string;
}) {
  return (
    <div
      className={cn(
        "flex flex-col items-center gap-1 rounded-xl border border-border bg-surface p-4 text-center shadow-card",
        className,
      )}
    >
      {Icon ? (
        <Icon className="mb-1 size-5 text-accent" aria-hidden="true" />
      ) : null}
      <span className="font-serif text-2xl font-black tabular-nums">
        {value}
      </span>
      <span className="text-xs font-semibold tracking-wide text-muted uppercase">
        {label}
      </span>
      {hint ? (
        <span className="text-xs font-medium text-accent">{hint}</span>
      ) : null}
    </div>
  );
}
