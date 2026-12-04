import { serverApi } from "@/lib/api/server";
import type { PersonDetail } from "@/lib/api/types";

/** Name of a managed person for on-behalf pages (null when not found or not in the manager's scope). */
export async function managedPersonName(id: string): Promise<string | null> {
  try {
    const p = await serverApi<PersonDetail>(`/api/v1/admin/people/${encodeURIComponent(id)}`);
    return `${p.givenName} ${p.familyName}`;
  } catch {
    return null;
  }
}
