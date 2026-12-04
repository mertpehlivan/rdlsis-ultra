import { hasLocale } from "next-intl";
import { getRequestConfig } from "next-intl/server";
import { getPublicConfig } from "@/lib/api/public-config";
import { loadMessages } from "./messages";
import { routing } from "./routing";

const TIME_ZONES = { TR: "Europe/Istanbul", AZ: "Asia/Baku" } as const;

export default getRequestConfig(async ({ requestLocale }) => {
  const requested = await requestLocale;
  const locale = hasLocale(routing.locales, requested) ? requested : routing.defaultLocale;
  const config = await getPublicConfig();
  const region = config?.institution?.regionProfile ?? "TR";
  return {
    locale,
    messages: await loadMessages(locale),
    timeZone: TIME_ZONES[region],
  };
});
