/** Page of one record type under a CV root (`/panel/cv` or a managed person's `/panel/admin/people/<id>/cv`). */
export function cvTypeHref(cvHref: string, code: string): string {
  return `${cvHref}/type/${encodeURIComponent(code)}`;
}

/** Route param back to a record-type code; tolerates params that arrive already decoded. */
export function typeCodeParam(raw: string): string {
  try {
    return decodeURIComponent(raw);
  } catch {
    return raw;
  }
}
