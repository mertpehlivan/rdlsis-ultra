"use client";

import { Check, Languages } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { useTransition } from "react";
import { Button } from "@/components/ui/button";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { usePathname, useRouter } from "@/i18n/navigation";
import { routing, type AppLocale } from "@/i18n/routing";

/** Language switcher with native language names; keeps the current path and query. */
export function LocaleSwitcher({ compact = false }: { compact?: boolean }) {
  const t = useTranslations("locale");
  const locale = useLocale();
  const pathname = usePathname();
  const router = useRouter();
  const [pending, startTransition] = useTransition();

  const switchTo = (next: AppLocale) => {
    // Read the query at click time (avoids a Suspense boundary for useSearchParams on static pages).
    const query = Object.fromEntries(new URLSearchParams(window.location.search).entries());
    startTransition(() => {
      router.replace({ pathname, query }, { locale: next });
    });
  };

  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <Button
          variant="ghost"
          size={compact ? "icon" : "sm"}
          // The name starts with the visible locale code (WCAG 2.5.3 label in name).
          aria-label={`${locale.toUpperCase()} – ${t("label")}: ${t(locale)}`}
          disabled={pending}
        >
          <Languages aria-hidden="true" />
          {compact ? null : <span className="uppercase">{locale}</span>}
        </Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent>
        <DropdownMenuLabel>{t("label")}</DropdownMenuLabel>
        {routing.locales.map((l) => {
          const current = l === locale;
          return (
            <DropdownMenuItem key={l} lang={l} onSelect={() => switchTo(l)} aria-current={current || undefined}>
              <span className="flex-1">{t(l)}</span>
              {current ? <Check className="text-accent!" aria-hidden="true" /> : null}
            </DropdownMenuItem>
          );
        })}
      </DropdownMenuContent>
    </DropdownMenu>
  );
}
