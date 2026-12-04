"use client";

import { KeyRound, LogOut, UserRound } from "lucide-react";
import { useTranslations } from "next-intl";
import { useTransition } from "react";
import { Button } from "@/components/ui/button";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { toast } from "@/components/ui/toast";
import { Link, useRouter } from "@/i18n/navigation";
import { authApi } from "@/lib/api/endpoints";
import { useProblemMessage } from "@/lib/use-messages";

function initials(name: string) {
  return name
    .split(/\s+/)
    .filter(Boolean)
    .slice(0, 2)
    .map((p) => p[0]?.toLocaleUpperCase())
    .join("");
}

export function UserMenu({ user }: { user: { displayName: string; email: string } }) {
  const t = useTranslations("nav");
  const tc = useTranslations("common");
  const problem = useProblemMessage();
  const router = useRouter();
  const [pending, startTransition] = useTransition();

  const signOut = async () => {
    try {
      await authApi.logout();
      startTransition(() => {
        router.replace("/auth/login");
        router.refresh();
      });
    } catch (e) {
      toast.error(problem(e));
    }
  };

  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <Button variant="ghost" className="h-10 gap-2 px-2" disabled={pending}>
          <span
            aria-hidden="true"
            className="flex size-8 items-center justify-center rounded-full border border-border bg-surface-2 text-xs font-semibold"
          >
            {initials(user.displayName)}
          </span>
          <span className="hidden max-w-40 truncate text-sm font-medium md:inline">{user.displayName}</span>
          {/* Name from content (no aria-label), so the visible name is part of it (WCAG 2.5.3). */}
          <span className="sr-only md:hidden">{user.displayName}</span>
          <span className="sr-only">{t("userMenu")}</span>
        </Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent className="w-64">
        <DropdownMenuLabel className="flex flex-col gap-0.5">
          <span className="truncate text-sm font-medium text-fg">{user.displayName}</span>
          <span className="truncate">{user.email}</span>
        </DropdownMenuLabel>
        <DropdownMenuSeparator />
        <DropdownMenuItem asChild>
          <Link href="/panel/account">
            <UserRound aria-hidden="true" />
            {t("account")}
          </Link>
        </DropdownMenuItem>
        <DropdownMenuItem asChild>
          <Link href="/panel/account/security">
            <KeyRound aria-hidden="true" />
            {t("security")}
          </Link>
        </DropdownMenuItem>
        <DropdownMenuSeparator />
        <DropdownMenuItem onSelect={signOut}>
          <LogOut aria-hidden="true" />
          {tc("signOut")}
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}
