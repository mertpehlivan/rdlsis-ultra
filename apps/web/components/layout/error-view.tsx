"use client";

import { ServerCrash, WifiOff } from "lucide-react";
import { useTranslations } from "next-intl";
import { useEffect, useRef } from "react";
import { Button } from "@/components/ui/button";
import { EmptyState } from "@/components/ui/empty-state";
import { Link } from "@/i18n/navigation";
import { isApiError } from "@/lib/api/errors";
import { isSessionExpired, redirectToLogin } from "@/lib/session-expiry";

/** Props Next passes to error.tsx boundaries; a value thrown in client code may not be an Error. */
export interface BoundaryProps {
  error: unknown;
  retry: () => void;
}

/** Network failures surface as ApiError(0) from the API client, or as fetch/chunk-load errors. */
function isNetworkError(error: unknown): boolean {
  if (isApiError(error)) return error.code === "network_error";
  if (!(error instanceof Error)) return false;
  return (
    error.name === "ChunkLoadError" ||
    /failed to fetch|networkerror|load failed|loading chunk/i.test(error.message ?? "") ||
    (typeof navigator !== "undefined" && navigator.onLine === false)
  );
}

/**
 * Localised error boundary body. Never shows the error message or stack (server errors reach the
 * browser as a digest only; client errors may carry internals) — just the digest as a reference
 * the user can quote to support. An expired session leads to the sign-in page with a returnTo.
 */
export function ErrorView({ error, retry, fullPage = false }: BoundaryProps & { fullPage?: boolean }) {
  const t = useTranslations("pages");
  const tc = useTranslations("common");
  const heading = useRef<HTMLSpanElement>(null);
  const expired = isSessionExpired(error);
  const network = !expired && isNetworkError(error);
  const digest = error instanceof Error && "digest" in error && typeof error.digest === "string" ? error.digest : null;

  useEffect(() => {
    if (expired) {
      redirectToLogin();
      return;
    }
    // Move focus to the message so keyboard and screen-reader users notice the page changed.
    heading.current?.focus();
  }, [expired]);

  if (expired) return null;

  const body = (
    <EmptyState
      icon={network ? WifiOff : ServerCrash}
      title={
        <span ref={heading} tabIndex={-1} className="text-2xl outline-none" role="heading" aria-level={1}>
          {network ? t("errorNetworkTitle") : t("errorTitle")}
        </span>
      }
      description={
        <>
          {network ? t("errorNetworkBody") : t("errorBody")}
          {digest ? (
            <span className="mt-2 block font-mono text-xs">{t("errorReference", { digest })}</span>
          ) : null}
        </>
      }
      action={
        <div className="flex flex-wrap justify-center gap-2">
          <Button onClick={retry}>{tc("retry")}</Button>
          <Button asChild variant="secondary">
            <Link href="/">{t("backHome")}</Link>
          </Button>
        </div>
      }
    />
  );

  if (fullPage) {
    return (
      <main id="main" className="flex min-h-dvh items-center justify-center px-4">
        {body}
      </main>
    );
  }
  return <div className="flex flex-1 items-center justify-center px-4 py-10">{body}</div>;
}
