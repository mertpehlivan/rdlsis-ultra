import type messages from "@rdlultra/i18n/messages/tr.json";
import type { routing } from "@/i18n/routing";

declare module "next-intl" {
  interface AppConfig {
    Locale: (typeof routing.locales)[number];
    Messages: typeof messages;
  }
}

declare global {
  interface Window {
    /** CSP nonce for libraries that inject <style> elements (get-nonce); see lib/csp-nonce.ts. */
    __webpack_nonce__?: string;
  }
}
