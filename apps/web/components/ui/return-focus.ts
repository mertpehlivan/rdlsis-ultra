"use client";

import { useRef } from "react";

type AutoFocusHandler = (event: Event) => void;

/**
 * Focus return for dialogs opened from state rather than from a Radix Trigger (most dialogs here
 * are controlled: a button sets `open`). Radix only knows how to return focus to its own Trigger,
 * so without one keyboard users land on <body> after closing. This remembers the element that had
 * focus when the dialog opened and restores it on close (if it is still in the document).
 */
export function useReturnFocus(handlers: { onOpenAutoFocus?: AutoFocusHandler; onCloseAutoFocus?: AutoFocusHandler } = {}) {
  const previous = useRef<HTMLElement | null>(null);
  return {
    onOpenAutoFocus: (event: Event) => {
      const active = document.activeElement;
      previous.current = active instanceof HTMLElement && active !== document.body ? active : null;
      handlers.onOpenAutoFocus?.(event);
    },
    onCloseAutoFocus: (event: Event) => {
      handlers.onCloseAutoFocus?.(event);
      if (event.defaultPrevented) return;
      const target = previous.current;
      previous.current = null;
      if (target?.isConnected) {
        event.preventDefault();
        target.focus({ preventScroll: true });
      }
    },
  };
}
