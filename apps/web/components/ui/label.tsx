"use client";

import * as LabelPrimitive from "@radix-ui/react-label";
import { useTranslations } from "next-intl";
import type { ComponentProps } from "react";
import { cn } from "@/lib/utils";

export interface LabelProps extends ComponentProps<typeof LabelPrimitive.Root> {
  required?: boolean;
}

export function Label({ className, required, children, ...props }: LabelProps) {
  const t = useTranslations("ui");
  return (
    <LabelPrimitive.Root className={cn("text-sm leading-5 font-medium text-fg", className)} {...props}>
      {children}
      {required ? (
        <>
          <span aria-hidden="true" className="ms-0.5 text-danger">
            *
          </span>
          <span className="sr-only">{t("requiredMark")}</span>
        </>
      ) : null}
    </LabelPrimitive.Root>
  );
}
