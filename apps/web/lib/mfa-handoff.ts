"use client";

import { useSyncExternalStore } from "react";

/**
 * Hands the first administrator's MFA enrolment token (shown once at the end of setup) to the security page
 * in the same browser tab, so it need not be pasted. sessionStorage: per tab, gone when the tab closes, and
 * removed as soon as two-factor authentication is enabled.
 */
const KEY = "rdlultra.mfaEnrolmentToken";

function read(): string | null {
  try {
    return window.sessionStorage.getItem(KEY);
  } catch {
    return null;
  }
}

export function rememberEnrolmentToken(token: string): void {
  try {
    window.sessionStorage.setItem(KEY, token);
  } catch {
    // Storage may be unavailable (privacy mode); the token stays visible for copying.
  }
}

export function forgetEnrolmentToken(): void {
  try {
    window.sessionStorage.removeItem(KEY);
  } catch {
    // nothing stored
  }
}

function subscribe(onChange: () => void): () => void {
  window.addEventListener("storage", onChange);
  return () => window.removeEventListener("storage", onChange);
}

/** The remembered token (null on the server and when none is stored). */
export function useRememberedEnrolmentToken(): string | null {
  return useSyncExternalStore(subscribe, read, () => null);
}
