"use client";

import { MutationCache, QueryCache, QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { ThemeProvider } from "next-themes";
import { useState, type ReactNode } from "react";
import { isApiError } from "@/lib/api/errors";
import { installCspNonce } from "@/lib/csp-nonce";
import { isSessionExpired, redirectToLogin } from "@/lib/session-expiry";
import { OfflineNotice } from "@/components/layout/offline-notice";
import { Toaster } from "@/components/ui/toast";

/** An expired session anywhere in the panel leads to the sign-in page (with returnTo). */
function onApiError(error: unknown) {
  if (isSessionExpired(error)) redirectToLogin();
}

function makeQueryClient() {
  return new QueryClient({
    queryCache: new QueryCache({ onError: onApiError }),
    mutationCache: new MutationCache({ onError: onApiError }),
    defaultOptions: {
      queries: {
        staleTime: 30_000,
        refetchOnWindowFocus: false,
        // Do not hammer the API on client errors (4xx); retry transient failures once.
        retry: (count, error) => count < 1 && !(isApiError(error) && error.status >= 400 && error.status < 500),
      },
      mutations: { retry: false },
    },
  });
}

export function Providers({ children }: { children: ReactNode }) {
  const [client] = useState(makeQueryClient);
  // Strict-CSP pages carry a nonce; injected <style> elements need it (undefined on the portal).
  const [nonce] = useState(installCspNonce);
  return (
    <ThemeProvider
      attribute="class"
      defaultTheme="system"
      enableSystem
      disableTransitionOnChange
      nonce={nonce}
      // The pre-paint theme script is THEME_INIT_SCRIPT in the root layout (allowed by its CSP
      // hash); next-themes' own inline copy cannot carry a nonce on static pages, so it is inert.
      scriptProps={{ type: "application/json" }}
    >
      <QueryClientProvider client={client}>
        {children}
        <Toaster />
        <OfflineNotice />
      </QueryClientProvider>
    </ThemeProvider>
  );
}
