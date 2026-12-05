import { redirectToLogin } from "@/lib/session-expiry";
import { ApiError, toApiError } from "./errors";

/**
 * Browser API client. Same-origin (/api is rewritten to the backend by next.config.ts), so
 * the HttpOnly session cookie travels automatically; the web app never sees a token.
 * Unsafe methods carry the double-submit CSRF header read from the XSRF-TOKEN cookie.
 */

const UNSAFE = new Set(["POST", "PUT", "PATCH", "DELETE"]);
const CSRF_COOKIE = "XSRF-TOKEN";
const CSRF_HEADER = "X-XSRF-TOKEN";

export type QueryValue = string | number | boolean | null | undefined;

export interface ApiInit extends Omit<RequestInit, "body"> {
  /** JSON-serialised request body. */
  json?: unknown;
  query?: Record<string, QueryValue>;
}

function readCookie(name: string): string | null {
  if (typeof document === "undefined") {
    return null;
  }
  for (const part of document.cookie.split(";")) {
    const [k, ...v] = part.trim().split("=");
    if (k === name) {
      return decodeURIComponent(v.join("="));
    }
  }
  return null;
}

let csrfRequest: Promise<void> | null = null;

async function ensureCsrfToken(force: boolean): Promise<string | null> {
  if (!force) {
    const existing = readCookie(CSRF_COOKIE);
    if (existing) {
      return existing;
    }
  }
  csrfRequest ??= fetch("/api/v1/auth/csrf", { credentials: "same-origin", cache: "no-store" })
    .then(() => undefined)
    .finally(() => {
      csrfRequest = null;
    });
  await csrfRequest;
  return readCookie(CSRF_COOKIE);
}

export function buildQuery(query: Record<string, QueryValue> | undefined): string {
  if (!query) {
    return "";
  }
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(query)) {
    if (value !== undefined && value !== null && value !== "") {
      params.set(key, String(value));
    }
  }
  const s = params.toString();
  return s ? `?${s}` : "";
}

async function send(path: string, init: ApiInit, method: string, forceCsrf: boolean): Promise<Response> {
  const { json, query, headers: initHeaders, ...rest } = init;
  const headers = new Headers(initHeaders);
  headers.set("Accept", "application/json, application/problem+json");
  if (json !== undefined) {
    headers.set("Content-Type", "application/json");
  }
  if (UNSAFE.has(method)) {
    const token = await ensureCsrfToken(forceCsrf);
    if (token) {
      headers.set(CSRF_HEADER, token);
    }
  }
  return fetch(`${path}${buildQuery(query)}`, {
    ...rest,
    method,
    headers,
    credentials: "same-origin",
    cache: "no-store",
    body: json === undefined ? undefined : JSON.stringify(json),
  });
}

async function isGenericForbidden(response: Response): Promise<boolean> {
  try {
    const body: unknown = await response.clone().json();
    return !(typeof body === "object" && body !== null && "code" in body) || body.code === "forbidden";
  } catch {
    return true;
  }
}

/**
 * Problem details of a failed response. A 401 "unauthenticated" means the session ended (time-out,
 * password change elsewhere, account disabled, MFA reset — security review M4): panel pages then lead
 * to the sign-in page at once instead of showing a stale screen (no-op outside the panel).
 */
async function failure(response: Response): Promise<ApiError> {
  const error = await toApiError(response);
  if (error.status === 401 && error.rawCode === "unauthenticated") {
    redirectToLogin();
  }
  return error;
}

export interface DownloadedFile {
  blob: Blob;
  /** File name from Content-Disposition (RFC 6266, filename* preferred), or null. */
  filename: string | null;
}

export function filenameFrom(disposition: string | null): string | null {
  if (!disposition) return null;
  const star = /filename\*\s*=\s*(?:UTF-8|utf-8)''([^;]+)/.exec(disposition);
  if (star?.[1]) {
    try {
      return decodeURIComponent(star[1].trim());
    } catch {
      return star[1].trim();
    }
  }
  const plain = /filename\s*=\s*"?([^";]+)"?/.exec(disposition);
  return plain?.[1]?.trim() ?? null;
}

/** Request whose successful response is a file (exports); errors are problem details as usual. */
export async function apiDownload(path: string, init: ApiInit = {}): Promise<DownloadedFile> {
  const method = (init.method ?? "GET").toUpperCase();
  let response: Response;
  try {
    response = await send(path, init, method, false);
    if (response.status === 403 && UNSAFE.has(method) && (await isGenericForbidden(response))) {
      response = await send(path, init, method, true);
    }
  } catch {
    throw new ApiError(0, "network_error");
  }
  if (!response.ok) {
    throw await failure(response);
  }
  return { blob: await response.blob(), filename: filenameFrom(response.headers.get("Content-Disposition")) };
}

/**
 * Request whose answer is either a file (2xx with a body that is not JSON, e.g. a finished report)
 * or a JSON acknowledgement (e.g. 202 with a background job id). Errors are problem details.
 */
export async function apiFileOrJson<T>(
  path: string,
  init: ApiInit = {},
): Promise<{ kind: "file"; file: DownloadedFile; headers: Headers } | { kind: "json"; status: number; body: T }> {
  const method = (init.method ?? "GET").toUpperCase();
  let response: Response;
  try {
    response = await send(path, init, method, false);
    if (response.status === 403 && UNSAFE.has(method) && (await isGenericForbidden(response))) {
      response = await send(path, init, method, true);
    }
  } catch {
    throw new ApiError(0, "network_error");
  }
  if (!response.ok) {
    throw await failure(response);
  }
  const type = response.headers.get("Content-Type") ?? "";
  if (/json/i.test(type)) {
    const text = await response.text();
    return { kind: "json", status: response.status, body: (text ? JSON.parse(text) : undefined) as T };
  }
  return {
    kind: "file",
    file: { blob: await response.blob(), filename: filenameFrom(response.headers.get("Content-Disposition")) },
    headers: response.headers,
  };
}

/** Typed request; resolves to the parsed JSON body (undefined for empty responses). */
export async function api<T = void>(path: string, init: ApiInit = {}): Promise<T> {
  const method = (init.method ?? "GET").toUpperCase();
  let response: Response;
  try {
    response = await send(path, init, method, false);
    // A rotated or missing CSRF token surfaces as a generic 403 "forbidden" from the security
    // filter (domain 403s carry their own code, e.g. account_disabled): refresh once and retry.
    if (response.status === 403 && UNSAFE.has(method) && (await isGenericForbidden(response))) {
      response = await send(path, init, method, true);
    }
  } catch {
    throw new ApiError(0, "network_error");
  }
  if (!response.ok) {
    throw await failure(response);
  }
  const text = await response.text();
  return (text ? JSON.parse(text) : undefined) as T;
}

/**
 * Raw file upload (`application/octet-stream` body, file name URL-encoded in `X-File-Name`) with upload progress, so
 * the API can stream large files through without multipart buffering; XMLHttpRequest because fetch reports no
 * upload progress. Same CSRF handling as {@link api}; resolves to the parsed JSON body.
 */
export async function apiUpload<T>(
  path: string,
  file: Blob,
  options: { filename?: string; onProgress?: (sent: number, total: number) => void; signal?: AbortSignal } = {},
): Promise<T> {
  const attempt = async (forceCsrf: boolean): Promise<{ status: number; text: string; type: string }> => {
    const token = await ensureCsrfToken(forceCsrf);
    return new Promise((resolve, reject) => {
      const xhr = new XMLHttpRequest();
      xhr.open("POST", path);
      xhr.withCredentials = true;
      xhr.setRequestHeader("Accept", "application/json, application/problem+json");
      if (token) xhr.setRequestHeader(CSRF_HEADER, token);
      xhr.upload.onprogress = (e) => {
        if (e.lengthComputable) options.onProgress?.(e.loaded, e.total);
      };
      xhr.onload = () => resolve({ status: xhr.status, text: xhr.responseText, type: xhr.getResponseHeader("Content-Type") ?? "" });
      xhr.onerror = () => reject(new ApiError(0, "network_error"));
      xhr.onabort = () => reject(new ApiError(0, "network_error"));
      options.signal?.addEventListener("abort", () => xhr.abort(), { once: true });
      xhr.setRequestHeader("Content-Type", "application/octet-stream");
      xhr.setRequestHeader("X-File-Name", encodeURIComponent(options.filename ?? (file instanceof File ? file.name : "upload.bin")));
      xhr.send(file);
    });
  };
  const toResponse = (r: { status: number; text: string; type: string }) =>
    new Response(r.text === "" ? null : r.text, { status: r.status, headers: { "Content-Type": r.type } });
  let r = await attempt(false);
  if (r.status === 403 && (await isGenericForbidden(toResponse(r)))) r = await attempt(true);
  if (r.status < 200 || r.status >= 300) throw await failure(toResponse(r));
  return (r.text ? JSON.parse(r.text) : undefined) as T;
}
