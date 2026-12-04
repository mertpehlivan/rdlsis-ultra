"use client";

import { WifiOff } from "lucide-react";
import { useTranslations } from "next-intl";
import { useSyncExternalStore } from "react";

function subscribe(onChange: () => void) {
  window.addEventListener("online", onChange);
  window.addEventListener("offline", onChange);
  return () => {
    window.removeEventListener("online", onChange);
    window.removeEventListener("offline", onChange);
  };
}

/** Polite, non-blocking notice while the browser reports no network connection. */
export function OfflineNotice() {
  const t = useTranslations("pages");
  const offline = useSyncExternalStore(
    subscribe,
    () => !navigator.onLine,
    () => false,
  );
  return (
    <div role="status" aria-live="polite" className="pointer-events-none fixed inset-x-0 bottom-4 z-50 flex justify-center px-4">
      {offline ? (
        <p className="pointer-events-auto flex items-center gap-2 rounded-md border border-warning/40 bg-warning-soft px-4 py-2 text-sm text-fg shadow-md">
          <WifiOff className="size-4 shrink-0 text-warning" aria-hidden="true" />
          {t("offline")}
        </p>
      ) : null}
    </div>
  );
}
