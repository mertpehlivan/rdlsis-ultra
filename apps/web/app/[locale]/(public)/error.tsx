"use client";

import { ErrorView, type BoundaryProps } from "@/components/layout/error-view";

/** Portal pages fail inside the portal frame (header, footer and search stay usable). */
export default function PortalError({ error, retry }: BoundaryProps) {
  return <ErrorView error={error} retry={retry} />;
}
