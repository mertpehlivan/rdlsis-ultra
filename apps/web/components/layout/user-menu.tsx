"use client";

import { KeyRound, LogOut, UserRound } from "lucide-react";
import { useTranslations } from "next-intl";
import { useQuery } from "@tanstack/react-query";
import { useState, useTransition } from "react";
import { AcademicAvatar } from "@/components/public/academic-avatar";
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
import { authApi, peopleApi } from "@/lib/api/endpoints";
import { myAvatarKey } from "@/lib/avatar";
import { useHydrated } from "@/lib/use-hydrated";
import { useProblemMessage } from "@/lib/use-messages";

function initials(name: string) {
  return name
    .split(/\s+/)
    .filter(Boolean)
    .slice(0, 2)
    .map((p) => p[0]?.toLocaleUpperCase())
    .join("");
}

/**
 * Photo of the signed-in person. Rendered after hydration (the URL carries a client-side version), falling back to
 * the academic placeholder when there is no photo; accounts without a researcher record keep their initials.
 */
function MyAvatar({ personId, displayName }: { personId: string | null | undefined; displayName: string }) {
  const hydrated = useHydrated();
  const version = useQuery({
    queryKey: myAvatarKey(personId ?? ""),
    queryFn: () => Date.now(),
    enabled: hydrated && !!personId,
    staleTime: Infinity,
  });
  const [failed, setFailed] = useState<number | null>(null);
  if (!personId) {
    return (
      <span
        aria-hidden="true"
        className="flex size-8 items-center justify-center rounded-full border border-border bg-surface-2 text-xs font-semibold"
      >
        {initials(displayName)}
      </span>
    );
  }
  if (!hydrated || version.data === undefined || failed === version.data) {
    return <AcademicAvatar className="size-8 border border-border" />;
  }
  const v = version.data;
  return (
    // eslint-disable-next-line @next/next/no-img-element -- API-served avatar behind the session cookie
    <img
      src={`${peopleApi.avatarUrl(personId)}?v=${v}`}
      alt=""
      decoding="async"
      onError={() => setFailed(v)}
      className="size-8 shrink-0 rounded-full border border-border bg-accent-soft object-cover"
    />
  );
}

export function UserMenu({ user }: { user: { displayName: string; email: string; personId?: string | null } }) {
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
          <MyAvatar personId={user.personId} displayName={user.displayName} />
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
