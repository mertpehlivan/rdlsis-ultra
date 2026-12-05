/**
 * RFC 9457 problem details. The backend's stable `code` is translated on the client
 * (messages: problem.*); `detail` is developer text and is never shown to users.
 */

export const PROBLEM_CODES = [
  "invalid_credentials",
  "too_many_attempts",
  "mfa_invalid",
  "mfa_not_pending",
  "mfa_not_staged",
  "mfa_already_enabled",
  "mfa_enrolment_token_required",
  "mfa_enrolment_token_invalid",
  "token_invalid",
  "account_disabled",
  "password_too_short",
  "password_too_long",
  "password_contains_email",
  "password_too_simple",
  "password_incorrect",
  "email_taken",
  "email_linked_to_other_person",
  "setup_token_invalid",
  "setup_completed",
  "setup_unavailable",
  "unsupported_locale",
  "default_locale_not_required",
  "missing_required_translation",
  "stale_version",
  "role_exists",
  "unknown_permission",
  "status_not_assignable",
  "invalid_date_range",
  "start_date_required",
  "unknown_reference",
  "list_exists",
  "invalid_root",
  "invalid_parent",
  "root_type_must_be_root",
  "move_creates_cycle",
  "has_active_children",
  "invalid_merge",
  "unknown_person",
  "use_erase_endpoint",
  "appointment_unit_type_mismatch",
  "identifier_format",
  "orcid_checksum",
  "identifier_taken",
  "record_type_exists",
  "record_type_inactive",
  "form_not_published",
  "wrong_record_kind",
  "no_draft",
  "publish_blocked",
  "core_kind_conflict",
  "pack_checksum_invalid",
  "pack_format_unsupported",
  "pack_file_invalid",
  "duplicate_publication",
  "duplicate_record",
  "join_request_closed",
  "identifier_required",
  "duplicate_unit",
  "version_required",
  "catalogue_install_failed",
  "already_contributor",
  "already_participant",
  "not_a_contributor",
  "not_a_participant",
  "invalid_position",
  "position_taken",
  "no_person_profile",
  "no_publication_record_type",
  "author_position_required",
  "no_supported_identifier",
  "maw_not_configured",
  "maw_circuit_open",
  "maw_unreachable",
  "maw_budget_exhausted",
  "maw_researcher_unknown",
  "maw_schema_unsupported",
  "maw_unexpected_result",
  "maw_error",
  "stats_not_permitted",
  "out_of_scope",
  "individual_evaluation",
  "class_s1_required",
  "budget_class_required",
  "class_s2_required",
  "named_level_required",
  "aggregated_only",
  "drill_not_supported",
  "export_not_permitted",
  "named_export_not_permitted",
  "period_not_frozen",
  "period_already_frozen",
  "year_range_required",
  "source_without_yearly_series",
  "dimension_not_allowed",
  "filter_not_allowed",
  "unknown_filter",
  "unknown_option",
  "invalid_filter",
  "invalid_option",
  "invalid_metric",
  "invalid_group_by",
  "k_below_minimum",
  "unknown_default",
  "label_required",
  "unknown_dashboard",
  "invalid_setting",
  "unknown_setting",
  "reason_required",
  "name_required",
  "invalid_code",
  "weights_must_sum_to_one",
  "not_a_draft",
  "invalid_components",
  "invalid_weight_or_threshold",
  "invalid_normalization",
  "invalid_window",
  "targets_manage_required",
  "report_not_permitted",
  "frozen_period_required",
  "report_not_ready",
  "report_failed",
  "report_year_required",
  "person_required",
  "invalid_format",
  "invalid_frequency",
  "invalid_parameter",
  "dashboard_not_permitted",
  "exchange_rate_exists",
  "invalid_currency",
  "invalid_year",
  "invalid_rate",
  "source_required",
  "target_exists",
  "invalid_target",
  "month_without_year",
  "invalid_cefr_level",
  "exam_required",
  "ticket_closed",
  "invalid_status_transition",
  "assignee_not_support_staff",
  "invalid_form_token",
  "form_submitted_too_fast",
  "form_token_expired",
  "form_token_used",
  "too_many_requests",
  "invalid_verification_token",
  "verification_expired",
  "invalid_unsubscribe_token",
  "unknown_mail_category",
  "campaign_content_required",
  "campaign_audience_required",
  "campaign_not_draft",
  "campaign_finished",
  "invalid_person_status",
  "unknown_notification_type",
  "invalid_digest_setting",
  // configuration and setup wizard (O3)
  "config_apply_running",
  "invalid_settings",
  "pack_kind_invalid",
  "ror_unreachable",
  "first_backup_started",
  "logo_empty",
  "logo_too_large",
  "logo_unsupported_type",
  "logo_svg_active_content",
  "photo_empty",
  "photo_too_large",
  "photo_unsupported_type",
  "invalid_wos_ut",
  "invalid_scopus_eid",
  "invalid_pmid",
  "invalid_openalex_id",
  "invalid_citations",
  "invalid_quartile",
  "invalid_metric_year",
  "invalid_journal_metric",
  "invalid_fwci",
  "invalid_citation_percentile",
  "invalid_author_count",
  "invalid_country",
  "unknown_index",
  "invalid_citation_year",
  "unknown_citation_category",
  "validation_failed",
  "malformed_request",
  "not_found",
  "forbidden",
  "unauthenticated",
  "internal_error",
  "network_error",
  "unknown",
] as const;

export type ProblemCode = (typeof PROBLEM_CODES)[number];

/** A field-level problem. `field` is the request path (Bean Validation `field` or form-engine `path`). */
export interface FieldProblem {
  field: string;
  code: string;
}

export class ApiError extends Error {
  readonly status: number;
  readonly code: ProblemCode;
  /** The raw code as sent by the server, even if this client does not know it yet. */
  readonly rawCode: string;
  readonly errors: FieldProblem[];
  /** Additional problem members (e.g. existingPublicId, schemaErrors). */
  readonly body: Record<string, unknown>;
  /** Seconds to wait before retrying (Retry-After of a 429), or null when the server did not say. */
  readonly retryAfter: number | null;

  constructor(
    status: number,
    rawCode: string,
    errors: FieldProblem[] = [],
    body: Record<string, unknown> = {},
    retryAfter: number | null = null,
  ) {
    super(`API ${status}: ${rawCode}`);
    this.name = "ApiError";
    this.status = status;
    this.rawCode = rawCode;
    this.code = normalizeCode(rawCode);
    this.errors = errors;
    this.body = body;
    this.retryAfter = retryAfter;
  }
}

export function isProblemCode(value: string): value is ProblemCode {
  return (PROBLEM_CODES as readonly string[]).includes(value);
}

/** maw_error_502 etc. collapse into one translated message. */
function normalizeCode(raw: string): ProblemCode {
  if (isProblemCode(raw)) return raw;
  if (raw.startsWith("maw_error_")) return "maw_error";
  return "unknown";
}

export function isApiError(value: unknown): value is ApiError {
  return value instanceof ApiError;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

function parseFieldErrors(value: unknown): FieldProblem[] {
  if (!Array.isArray(value)) {
    return [];
  }
  return value.flatMap((e: unknown) => {
    if (!isRecord(e) || typeof e.code !== "string") return [];
    const field = typeof e.field === "string" ? e.field : typeof e.path === "string" ? e.path : null;
    return field === null ? [] : [{ field, code: e.code }];
  });
}

function codeForStatus(status: number): ProblemCode {
  if (status === 401) return "unauthenticated";
  if (status === 403) return "forbidden";
  if (status === 404) return "not_found";
  if (status >= 500) return "internal_error";
  return "unknown";
}

/** Retry-After as delta-seconds or an HTTP date (RFC 9110 §10.2.3); null when absent or unreadable. */
export function parseRetryAfter(value: string | null, now: number = Date.now()): number | null {
  if (!value) return null;
  const trimmed = value.trim();
  if (/^\d+$/.test(trimmed)) return Number(trimmed);
  const at = Date.parse(trimmed);
  return Number.isNaN(at) ? null : Math.max(0, Math.ceil((at - now) / 1000));
}

/** Builds an ApiError from a non-2xx response, tolerating non-problem bodies. */
export async function toApiError(response: Response): Promise<ApiError> {
  let body: unknown = null;
  try {
    body = await response.json();
  } catch {
    body = null;
  }
  const retryAfter = response.status === 429 ? parseRetryAfter(response.headers.get("Retry-After")) : null;
  if (isRecord(body) && typeof body.code === "string") {
    return new ApiError(response.status, body.code, parseFieldErrors(body.errors), body, retryAfter);
  }
  return new ApiError(response.status, response.status === 429 ? "too_many_requests" : codeForStatus(response.status), [], {}, retryAfter);
}
