import type { ReactNode } from "react";
import { cn } from "@/lib/utils";

/** Titled page section; `id` wires aria-labelledby. */
export function Section({
  id,
  title,
  description,
  action,
  children,
  className,
  level = 2,
}: {
  id: string;
  title: ReactNode;
  description?: ReactNode;
  action?: ReactNode;
  children: ReactNode;
  className?: string;
  level?: 2 | 3;
}) {
  const Heading = `h${level}` as "h2";
  return (
    <section aria-labelledby={id} className={cn("flex flex-col gap-4", className)}>
      <div className="flex flex-wrap items-end justify-between gap-2">
        <div className="flex flex-col gap-1">
          <Heading id={id} className={cn("font-serif font-semibold", level === 2 ? "text-2xl" : "text-xl")}>
            {title}
          </Heading>
          {description ? <p className="text-sm text-muted">{description}</p> : null}
        </div>
        {action}
      </div>
      {children}
    </section>
  );
}

/** Standard portal content width. */
export function Container({ children, className }: { children: ReactNode; className?: string }) {
  return <div className={cn("mx-auto w-full max-w-6xl px-4 sm:px-6", className)}>{children}</div>;
}
