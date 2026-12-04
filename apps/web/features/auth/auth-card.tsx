import type { LucideIcon } from "lucide-react";
import type { ReactNode } from "react";
import { Card, CardContent } from "@/components/ui/card";

export function AuthCard({
  icon: Icon,
  title,
  description,
  children,
  footer,
}: {
  icon: LucideIcon;
  title: ReactNode;
  description?: ReactNode;
  children: ReactNode;
  footer?: ReactNode;
}) {
  return (
    <Card>
      <CardContent className="flex flex-col gap-6 px-6 py-8 sm:px-8">
        <div className="flex flex-col gap-3">
          <span className="flex size-10 items-center justify-center rounded-md bg-accent-soft text-accent">
            <Icon className="size-5" aria-hidden="true" />
          </span>
          <h1 className="font-serif text-2xl font-semibold">{title}</h1>
          {description ? <p className="text-sm leading-6 text-muted">{description}</p> : null}
        </div>
        {children}
      </CardContent>
      {footer ? <div className="border-t border-border px-6 py-4 text-center text-sm sm:px-8">{footer}</div> : null}
    </Card>
  );
}
