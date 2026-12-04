"use client";

import { createContext } from "react";
import type { Provenance } from "@/lib/api/types";

export interface DynamicFormContextValue {
  /** The person whose CV is being edited (offered as "add myself" in contributor lists). */
  ownerPersonId?: string | null;
  ownerName?: string | null;
  /** Field provenance by core field name (or key): MAW / MANUAL / ADMIN. */
  provenance?: Record<string, Provenance> | null;
}

export const DynamicFormContext = createContext<DynamicFormContextValue>({});
