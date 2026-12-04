import type { StatsCapabilities } from "@/features/stats/context";
import type { AuthenticatedMe } from "@/lib/api/types";
import { hasPermission, scopeUnitsOf } from "@/lib/permissions";

/**
 * Controls offered in the statistics area, derived from the session's grants. Only a convenience:
 * the query engine re-derives scope, class, level and export rights for every request.
 */
/** Privileged statistics permissions (K36): effective only in an MFA-verified session. */
const MFA_STATS = ["stats.level.named", "stats.export.named", "stats.class.s1", "stats.class.s2"] as const;

export function statsCapabilities(me: AuthenticatedMe): StatsCapabilities {
  const verified = me.mfaVerified;
  return {
    scopeUnits: scopeUnitsOf(me, "stats.view"),
    named: verified && hasPermission(me, "stats.level.named"),
    canExport: hasPermission(me, "stats.export"),
    canExportNamed: verified && hasPermission(me, "stats.export.named"),
    compareOutOfScope: hasPermission(me, "stats.compare.outofscope.s0"),
    mfaLocked: !verified && MFA_STATS.some((p) => hasPermission(me, p)),
  };
}

/** Message namespaces the statistics client islands need. */
export const STATS_NAMESPACES = ["stats", "org", "sdg"] as const;
