import type { NextConfig } from "next";
import createNextIntlPlugin from "next-intl/plugin";

const withNextIntl = createNextIntlPlugin("./i18n/request.ts");

/**
 * The browser talks to the API same-origin through this rewrite, so the HttpOnly
 * ULTRA_SESSION and XSRF-TOKEN cookies are first-party. API_URL is read when the
 * Next server starts (dev) or when it is built (production build output).
 */
const apiUrl = (process.env.API_URL ?? "http://localhost:8080").replace(/\/+$/, "");

/**
 * Static security headers for every response. The Content-Security-Policy is per request (nonce)
 * and set in proxy.ts (lib/csp.ts); HSTS only in production builds (browsers ignore it over plain
 * HTTP, and the reverse proxy sets the same value in front of the app).
 */
const securityHeaders = [
  { key: "X-Content-Type-Options", value: "nosniff" },
  { key: "Referrer-Policy", value: "strict-origin-when-cross-origin" },
  { key: "X-Frame-Options", value: "DENY" },
  { key: "Cross-Origin-Opener-Policy", value: "same-origin" },
  { key: "Cross-Origin-Resource-Policy", value: "same-origin" },
  {
    key: "Permissions-Policy",
    value:
      "accelerometer=(), camera=(), display-capture=(), geolocation=(), gyroscope=(), hid=(), magnetometer=(), " +
      "microphone=(), midi=(), payment=(), serial=(), usb=(), xr-spatial-tracking=(), browsing-topics=()",
  },
  ...(process.env.NODE_ENV === "production"
    ? [{ key: "Strict-Transport-Security", value: "max-age=31536000; includeSubDomains" }]
    : []),
];

const nextConfig: NextConfig = {
  reactStrictMode: true,
  poweredByHeader: false,
  // No gzip in the Next server: it buffers proxied text/event-stream responses (Sistem live logs and job logs
  // through the /api rewrite would never reach the browser). The reverse proxy in front (Caddy, `encode`)
  // compresses everything in production.
  compress: false,
  // Container image (infra/docker/web.Dockerfile sets NEXT_OUTPUT=standalone): a self-contained server.js with only
  // the traced runtime files, no dev dependencies. Left off for local builds (pnpm symlinks on Windows).
  ...(process.env.NEXT_OUTPUT === "standalone" ? { output: "standalone" as const } : {}),
  transpilePackages: ["@rdlultra/i18n"],
  async rewrites() {
    return [
      { source: "/api/:path*", destination: `${apiUrl}/api/:path*` },
      // OAI-PMH base URL advertised to harvesters (PLAN §10/§12); production proxies may map it too.
      { source: "/oai", destination: `${apiUrl}/api/v1/public/oai` },
    ];
  },
  async headers() {
    return [{ source: "/:path*", headers: securityHeaders }];
  },
};

export default withNextIntl(nextConfig);
