"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Camera, Trash2 } from "lucide-react";
import { useTranslations } from "next-intl";
import { useEffect, useId, useRef, useState } from "react";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { AcademicAvatar } from "@/components/public/academic-avatar";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "@/components/ui/toast";
import { cvApi } from "@/lib/api/endpoints";
import { myAvatarKey } from "@/lib/avatar";
import type { Uuid } from "@/lib/api/types";
import { useProblemMessage } from "@/lib/use-messages";

const ACCEPT = "image/png,image/jpeg,image/webp,.png,.jpg,.jpeg,.webp";
/** Larger originals are refused before decoding (the uploaded photo itself is a small square JPEG). */
const MAX_SOURCE_BYTES = 20 * 1024 * 1024;
const SIZE = 512;

/**
 * Crops the picture to a centred square (a little above centre for portraits, where faces sit) and scales it to
 * at most 512×512 JPEG, so uploads stay far below the API limit and every avatar has the same shape.
 */
async function squarePhoto(file: File): Promise<Blob> {
  const bitmap = await createImageBitmap(file, { imageOrientation: "from-image" });
  try {
    const side = Math.min(bitmap.width, bitmap.height);
    const sx = (bitmap.width - side) / 2;
    const sy = bitmap.height > bitmap.width ? (bitmap.height - side) * 0.3 : (bitmap.height - side) / 2;
    const out = Math.min(SIZE, side);
    const canvas = document.createElement("canvas");
    canvas.width = out;
    canvas.height = out;
    const ctx = canvas.getContext("2d");
    if (!ctx) throw new Error("canvas");
    ctx.fillStyle = "#ffffff"; // transparent PNGs get a white background in JPEG
    ctx.fillRect(0, 0, out, out);
    ctx.imageSmoothingQuality = "high";
    ctx.drawImage(bitmap, sx, sy, side, side, 0, 0, out, out);
    return await new Promise<Blob>((resolve, reject) =>
      canvas.toBlob((b) => (b ? resolve(b) : reject(new Error("encode"))), "image/jpeg", 0.88),
    );
  } finally {
    bitmap.close();
  }
}

/** Profile photo of the CV owner: shown on the public profile (when public) and in the researcher directory. */
export function CvPhotoCard({ personId, personName, onBehalf }: { personId: Uuid; personName: string; onBehalf: boolean }) {
  const t = useTranslations("cv.photo");
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const fileId = useId();
  const hintId = useId();
  const fileRef = useRef<HTMLInputElement>(null);
  const key = ["cv", personId, "profile"] as const;
  const cv = useQuery({ queryKey: key, queryFn: () => (onBehalf ? cvApi.get(personId) : cvApi.mine()) });
  const [pending, setPending] = useState<{ blob: Blob; url: string } | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [confirmRemove, setConfirmRemove] = useState(false);

  useEffect(() => () => (pending ? URL.revokeObjectURL(pending.url) : undefined), [pending]);

  const version = cv.data?.photoVersion ?? null;
  const shown = pending?.url ?? (version ? cvApi.photoUrl(personId, version) : null);

  const reset = () => {
    setPending(null);
    if (fileRef.current) fileRef.current.value = "";
  };

  const choose = async (file: File | undefined) => {
    setError(null);
    if (!file) return;
    if (file.size > MAX_SOURCE_BYTES) {
      setError(t("tooLarge"));
      return;
    }
    try {
      const blob = await squarePhoto(file);
      setPending({ blob, url: URL.createObjectURL(blob) });
    } catch {
      setError(t("unreadable"));
    }
  };

  const save = async () => {
    if (!pending) return;
    setBusy(true);
    setError(null);
    try {
      await cvApi.uploadPhoto(personId, pending.blob);
      reset();
      await queryClient.invalidateQueries({ queryKey: key });
      await queryClient.invalidateQueries({ queryKey: myAvatarKey(personId) });
      toast.success(t("uploaded"));
    } catch (e) {
      setError(problem(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("title")}</CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-4">
        {error ? <Callout variant="danger">{error}</Callout> : null}
        <div className="flex flex-col gap-5 sm:flex-row sm:items-center">
          {cv.isPending ? (
            <Skeleton className="size-28 shrink-0 rounded-full" />
          ) : shown ? (
            // eslint-disable-next-line @next/next/no-img-element -- API-served photo (auth cookie), not a static asset
            <img
              src={shown}
              alt={t("alt", { name: personName })}
              className="size-28 shrink-0 rounded-full border border-border object-cover shadow-card"
            />
          ) : (
            <AcademicAvatar className="size-28 border border-border shadow-card" />
          )}
          <div className="flex min-w-0 flex-col gap-3">
            {pending ? (
              <>
                <p className="text-sm text-muted">{t("preview")}</p>
                <div className="flex flex-wrap gap-2">
                  <Button onClick={save} loading={busy}>
                    {t("save")}
                  </Button>
                  <Button variant="secondary" onClick={reset} disabled={busy}>
                    {t("cancel")}
                  </Button>
                </div>
              </>
            ) : (
              <>
                <input
                  ref={fileRef}
                  id={fileId}
                  type="file"
                  accept={ACCEPT}
                  className="sr-only"
                  aria-describedby={hintId}
                  onChange={(e) => void choose(e.target.files?.[0])}
                />
                <div className="flex flex-wrap gap-2">
                  <Button variant="secondary" onClick={() => fileRef.current?.click()}>
                    <Camera aria-hidden="true" />
                    {version ? t("change") : t("choose")}
                  </Button>
                  {version ? (
                    <Button variant="ghost" onClick={() => setConfirmRemove(true)}>
                      <Trash2 aria-hidden="true" />
                      {t("remove")}
                    </Button>
                  ) : null}
                </div>
              </>
            )}
            <p id={hintId} className="text-xs text-muted">
              {t("hint")}
            </p>
          </div>
        </div>
      </CardContent>
      <ConfirmDialog
        open={confirmRemove}
        onOpenChange={setConfirmRemove}
        title={t("removeTitle")}
        description={t("removeDescription")}
        confirmLabel={t("remove")}
        destructive
        onConfirm={async () => {
          await cvApi.removePhoto(personId);
          await queryClient.invalidateQueries({ queryKey: key });
          await queryClient.invalidateQueries({ queryKey: myAvatarKey(personId) });
          toast.success(t("removed"));
        }}
      />
    </Card>
  );
}
