"use client";

import { CheckCircle2, Clock, Download, ShieldAlert } from "lucide-react";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Dialog, DialogContent, DialogFooter } from "@/components/ui/dialog";
import type { DownloadLink } from "@/lib/api/system-types";
import { formatCountdown, opsDownloadHref } from "@/lib/backup-time";
import { useInstant } from "@/lib/use-format";
import { ErrorExplanation, useNow } from "./shared";

/** What the downloaded file is and what is needed to open it (shown before and after creating the link). */
export function DownloadNotes() {
  const t = useTranslations("system.download");
  return (
    <Callout variant="warning">
      <span className="flex flex-col gap-1.5">
        <span>{t("protectedNote")}</span>
        <span>{t("keyNote")}</span>
      </span>
    </Callout>
  );
}

/**
 * The created link: single use, 15 minutes. A same-origin anchor (no script, works under the panel's CSP); after
 * a click or once expired, the anchor is removed.
 */
export function DownloadReady({ link, onClose }: { link: DownloadLink; onClose: () => void }) {
  const t = useTranslations("system.download");
  const tu = useTranslations("ui");
  const instant = useInstant();
  const now = useNow(1000);
  const [used, setUsed] = useState(false);
  const href = opsDownloadHref(link.url, typeof window === "undefined" ? "" : window.location.origin);
  const expires = Date.parse(link.expiresAt);
  const remaining = Number.isNaN(expires) ? 0 : expires - now;
  const expired = remaining <= 0;

  return (
    <Dialog
      open
      onOpenChange={(o) => {
        if (!o) onClose();
      }}
    >
      <DialogContent
        title={t("readyTitle")}
        description={t("readyBody", { time: instant(link.expiresAt) })}
        size="md"
      >
        <div className="flex flex-col gap-4">
          {!href ? (
            <ErrorExplanation error="download_link_invalid" />
          ) : used ? (
            <p role="status" className="inline-flex items-center gap-2 text-sm font-medium text-success">
              <CheckCircle2 className="size-4 shrink-0" aria-hidden="true" />
              {t("used")}
            </p>
          ) : expired ? (
            <p role="status" className="inline-flex items-center gap-2 text-sm font-medium text-danger">
              <Clock className="size-4 shrink-0" aria-hidden="true" />
              {t("expired")}
            </p>
          ) : (
            <div className="flex flex-col gap-2">
              <Button asChild>
                <a href={href} download onClick={() => setUsed(true)}>
                  <Download aria-hidden="true" />
                  {t("button")}
                  {link.backup ? <span className="font-mono text-xs">({link.backup})</span> : null}
                </a>
              </Button>
              <p className="inline-flex items-center gap-1.5 text-sm text-muted tabular-nums">
                <Clock className="size-4 shrink-0" aria-hidden="true" />
                {t("remaining", { time: formatCountdown(remaining) })}
              </p>
            </div>
          )}
          <DownloadNotes />
          <p className="inline-flex items-start gap-1.5 text-xs text-muted">
            <ShieldAlert className="mt-0.5 size-3.5 shrink-0" aria-hidden="true" />
            {t("description")}
          </p>
        </div>
        <DialogFooter className="mt-4">
          <Button type="button" variant="secondary" onClick={onClose}>
            {tu("close")}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
