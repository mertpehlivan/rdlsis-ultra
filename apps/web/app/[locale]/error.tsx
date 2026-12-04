"use client";

import { ErrorView, type BoundaryProps } from "@/components/layout/error-view";

/** Errors outside the portal and panel frames (e.g. in the auth or setup screens). */
export default function ErrorPage({ error, retry }: BoundaryProps) {
  return <ErrorView error={error} retry={retry} fullPage />;
}
