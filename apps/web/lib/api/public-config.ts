import { cache } from "react";
import { serverApi } from "./server";
import type { Me, PublicConfig } from "./types";

/** Runtime branding and locale configuration (K8: never build-time). Null when the API is unreachable. */
export const getPublicConfig = cache(async (): Promise<PublicConfig | null> => {
  try {
    return await serverApi<PublicConfig>("/api/v1/public/config", {
      withSession: false,
      revalidate: 60,
      tags: ["public-config"],
    });
  } catch {
    return null;
  }
});

/**
 * The current session's user (deduplicated per render). /auth/me answers anonymous callers with
 * `authenticated: false`, so an exception here means the API is unavailable — let it reach the
 * error boundary rather than pretending the user is signed out.
 */
export const getMe = cache(async (): Promise<Me> => serverApi<Me>("/api/v1/auth/me"));
