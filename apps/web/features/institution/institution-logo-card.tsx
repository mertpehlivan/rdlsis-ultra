"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useId, useRef, useState, useTransition } from "react";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { ConfirmDialog } from "@/components/ui/alert-dialog";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "@/components/ui/toast";
import { useRouter } from "@/i18n/navigation";
import { refreshPublicConfig } from "@/lib/actions";
import { institutionApi, publicApi } from "@/lib/api/endpoints";
import { ApiError } from "@/lib/api/errors";
import { useProblemMessage } from "@/lib/use-messages";

const CONFIG_KEY = ["public", "config"] as const;
const ACCEPT = "image/png,image/jpeg,image/webp,image/svg+xml,.png,.jpg,.jpeg,.webp,.svg";
const MAX_BYTES = 512 * 1024;

/**
 * Institution logo (K8: runtime branding). The API decides the type from the file's bytes and rejects SVG with
 * active content; the client only pre-checks the size to spare a pointless upload.
 */
export function InstitutionLogoCard() {
  const t = useTranslations("institution.logo");
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const router = useRouter();
  const [, startTransition] = useTransition();
  const fileId = useId();
  const hintId = useId();
  const fileRef = useRef<HTMLInputElement>(null);
  const [file, setFile] = useState<File | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [confirmRemove, setConfirmRemove] = useState(false);

  const config = useQuery({ queryKey: CONFIG_KEY, queryFn: publicApi.config });
  const logoUrl = config.data?.institution?.logoUrl ?? null;

  const settle = async (message: string) => {
    toast.success(message);
    setFile(null);
    if (fileRef.current) fileRef.current.value = "";
    await queryClient.invalidateQueries({ queryKey: CONFIG_KEY });
    await refreshPublicConfig().catch(() => undefined);
    startTransition(() => router.refresh());
  };

  const upload = useMutation({
    mutationFn: (f: File) => institutionApi.uploadLogo(f),
    onSuccess: () => settle(t("uploaded")),
    onError: (e) => setError(problem(e)),
  });

  const remove = async () => {
    await institutionApi.removeLogo();
    await settle(t("removed"));
  };

  const onFile = (e: React.ChangeEvent<HTMLInputElement>) => {
    setError(null);
    const f = e.target.files?.[0] ?? null;
    if (f && f.size > MAX_BYTES) {
      setError(problem(new ApiError(422, "logo_too_large")));
      setFile(null);
      return;
    }
    setFile(f);
  };

  return (
    <Card>
      <CardHeader>
        <CardTitle>{t("title")}</CardTitle>
        <CardDescription>{t("description")}</CardDescription>
      </CardHeader>
      <CardContent className="flex flex-col gap-5">
        {error ? <Callout variant="danger">{error}</Callout> : null}
        <div className="flex flex-col gap-4 sm:flex-row sm:items-center">
          <div
            className="flex size-24 shrink-0 items-center justify-center rounded-lg border border-border bg-surface-2 p-2"
            aria-label={t("current")}
            role="img"
          >
            {config.isPending ? (
              <Skeleton className="size-full" />
            ) : logoUrl ? (
              // Runtime-configured logo served by the API (same origin); explicit size prevents layout shift.
              // eslint-disable-next-line @next/next/no-img-element
              <img src={logoUrl} alt="" width={80} height={80} className="size-full object-contain" />
            ) : null}
          </div>
          {!config.isPending && !logoUrl ? <p className="text-sm text-muted">{t("none")}</p> : null}
        </div>
        <div className="flex flex-col gap-2">
          <label htmlFor={fileId} className="text-sm font-medium">
            {t("fileLabel")}
          </label>
          <input
            id={fileId}
            ref={fileRef}
            type="file"
            accept={ACCEPT}
            aria-describedby={hintId}
            disabled={upload.isPending}
            onChange={onFile}
            className="block text-sm file:me-3 file:rounded-md file:border file:border-border-strong file:bg-surface file:px-3 file:py-1.5 file:text-sm file:font-medium file:text-fg hover:file:bg-surface-2"
          />
          <p id={hintId} className="text-xs text-muted">
            {t("hint")}
          </p>
        </div>
        <div className="flex flex-col-reverse gap-2 sm:flex-row sm:justify-end">
          {logoUrl ? (
            <Button variant="secondary" onClick={() => setConfirmRemove(true)} disabled={upload.isPending}>
              {t("remove")}
            </Button>
          ) : null}
          <Button onClick={() => file && upload.mutate(file)} disabled={!file} loading={upload.isPending}>
            {t("upload")}
          </Button>
        </div>
      </CardContent>
      <ConfirmDialog
        open={confirmRemove}
        onOpenChange={setConfirmRemove}
        title={t("removeTitle")}
        description={t("removeDescription")}
        confirmLabel={t("remove")}
        destructive
        onConfirm={remove}
      />
    </Card>
  );
}
