import { useSyncExternalStore } from "react";

const noop = () => () => {};

/**
 * False on the server and during hydration, true afterwards. Client components that read shared React Query data
 * gate on it: a query fetched by an earlier-hydrating component (the sidebar) may already hold data when a later
 * Suspense boundary hydrates, and rendering that data would not match the server HTML.
 */
export function useHydrated(): boolean {
  return useSyncExternalStore(
    noop,
    () => true,
    () => false,
  );
}
