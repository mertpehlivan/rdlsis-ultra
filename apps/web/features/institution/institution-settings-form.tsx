"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useState, useTransition } from "react";
import { FormProvider, useForm, type FieldPath } from "react-hook-form";
import { z } from "@/lib/zod";
import { Button } from "@/components/ui/button";
import { Callout } from "@/components/ui/callout";
import { Card, CardContent, CardFooter } from "@/components/ui/card";
import { Skeleton } from "@/components/ui/skeleton";
import { toast } from "@/components/ui/toast";
import { useRouter } from "@/i18n/navigation";
import { refreshPublicConfig } from "@/lib/actions";
import { isApiError } from "@/lib/api/errors";
import { institutionApi } from "@/lib/api/endpoints";
import type { SettingsData } from "@/lib/api/types";
import { applyAccent } from "@/lib/color";
import { applyServerFieldErrors, useProblemMessage } from "@/lib/use-messages";
import { institutionSchema } from "@/lib/validation";
import { InstitutionFields } from "./institution-fields";
import { fromSettingsData, INSTITUTION_SERVER_FIELDS, toSettingsData } from "./institution-form-model";

const schema = z.object({ institution: institutionSchema });
type Values = z.input<typeof schema>;
type Output = z.output<typeof schema>;

const QUERY_KEY = ["admin", "institution"] as const;

export function InstitutionSettingsForm() {
  const query = useQuery({ queryKey: QUERY_KEY, queryFn: institutionApi.get });
  const problem = useProblemMessage();

  if (query.isPending) {
    return (
      <Card>
        <CardContent className="flex flex-col gap-4">
          <Skeleton className="h-6 w-48" />
          <Skeleton className="h-10 w-full" />
          <Skeleton className="h-10 w-full" />
          <Skeleton className="h-32 w-full" />
        </CardContent>
      </Card>
    );
  }
  if (query.isError) {
    return <Callout variant="danger">{problem(query.error)}</Callout>;
  }
  return <Editor initial={query.data} />;
}

function Editor({ initial }: { initial: SettingsData }) {
  const t = useTranslations("institution");
  const tc = useTranslations("common");
  const problem = useProblemMessage();
  const queryClient = useQueryClient();
  const router = useRouter();
  const [, startTransition] = useTransition();
  const [error, setError] = useState<string | null>(null);

  const form = useForm<Values, unknown, Output>({
    resolver: zodResolver(schema),
    mode: "onTouched",
    defaultValues: { institution: fromSettingsData(initial) },
  });
  const {
    handleSubmit,
    reset,
    setError: setFieldError,
    formState: { isDirty },
  } = form;

  // Optimistic update: the cache and the live accent colour change immediately and roll back on failure.
  const mutation = useMutation({
    mutationFn: institutionApi.update,
    onMutate: async (next: SettingsData) => {
      await queryClient.cancelQueries({ queryKey: QUERY_KEY });
      const previous = queryClient.getQueryData<SettingsData>(QUERY_KEY);
      queryClient.setQueryData(QUERY_KEY, next);
      applyAccent(next.primaryColor);
      return { previous };
    },
    onError: (_err, _next, context) => {
      if (context?.previous) {
        queryClient.setQueryData(QUERY_KEY, context.previous);
        applyAccent(context.previous.primaryColor);
      }
    },
    onSuccess: async (_saved, next) => {
      reset({ institution: fromSettingsData(next) });
      toast.success(t("saved"));
      await refreshPublicConfig().catch(() => undefined);
      startTransition(() => router.refresh());
    },
  });

  const onSubmit = handleSubmit(async ({ institution }) => {
    setError(null);
    try {
      await mutation.mutateAsync(toSettingsData(institution));
    } catch (e) {
      setError(problem(e));
      if (!isApiError(e)) return;
      if (e.code === "missing_required_translation") setFieldError("institution.name", { type: "server" });
      if (e.code === "default_locale_not_required") setFieldError("institution.defaultLocale", { type: "server" });
      applyServerFieldErrors(
        e,
        setFieldError,
        Object.fromEntries(
          Object.entries(INSTITUTION_SERVER_FIELDS).map(([server, field]) => [server, field as FieldPath<Values>]),
        ),
      );
    }
  });

  return (
    <FormProvider {...form}>
      <form onSubmit={onSubmit} noValidate>
        <Card>
          <CardContent className="flex flex-col gap-6">
            {error ? <Callout variant="danger">{error}</Callout> : null}
            <InstitutionFields />
          </CardContent>
          <CardFooter className="sm:justify-between">
            <p className="text-sm text-muted" aria-live="polite">
              {isDirty ? t("unsaved") : ""}
            </p>
            <div className="flex flex-col-reverse gap-2 sm:flex-row">
              <Button
                variant="secondary"
                onClick={() => reset({ institution: fromSettingsData(initial) })}
                disabled={!isDirty || mutation.isPending}
              >
                {tc("cancel")}
              </Button>
              <Button type="submit" loading={mutation.isPending} disabled={!isDirty}>
                {mutation.isPending ? tc("saving") : tc("save")}
              </Button>
            </div>
          </CardFooter>
        </Card>
      </form>
    </FormProvider>
  );
}
