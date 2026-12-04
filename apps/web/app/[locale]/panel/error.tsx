"use client";

import { ErrorView, type BoundaryProps } from "@/components/layout/error-view";

/** Panel pages fail inside the panel frame, so navigation stays available. */
export default function PanelError({ error, retry }: BoundaryProps) {
  return <ErrorView error={error} retry={retry} />;
}
