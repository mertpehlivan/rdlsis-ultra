import { getLocale, getTranslations } from "next-intl/server";
import type { ReactNode } from "react";
import { getPublicConfig } from "@/lib/api/public-config";
import { resolveText } from "@/lib/localized";
import { cn } from "@/lib/utils";
import { Brand } from "./brand";
import { LocaleSwitcher } from "./locale-switcher";
import { SkipLink } from "./skip-link";
import { ThemeToggle } from "./theme-toggle";

/** Quiet frame for setup and authentication screens. */
export async function MinimalShell({ children, wide = false }: { children: ReactNode; wide?: boolean }) {
  const [t, locale, config] = await Promise.all([getTranslations("common"), getLocale(), getPublicConfig()]);
  const inst = config?.institution;
  const name = inst ? resolveText(inst.name, locale, inst.fallbackChain) : t("appName");
  return (
    <div className="flex min-h-dvh flex-col">
      <SkipLink />
      <header className="border-b border-border bg-surface">
        <div className={cn("mx-auto flex h-16 items-center justify-between gap-4 px-4 sm:px-6", wide ? "max-w-6xl" : "max-w-5xl")}>
          <Brand name={name} tagline={t("systemName")} shortName={inst?.shortName} logoUrl={inst?.logoUrl} />
          <div className="flex items-center gap-1">
            <LocaleSwitcher />
            <ThemeToggle />
          </div>
        </div>
      </header>
      <main id="main" tabIndex={-1} className="flex flex-1 flex-col outline-none">
        {children}
      </main>
    </div>
  );
}
