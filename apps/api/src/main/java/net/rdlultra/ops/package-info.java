/**
 * Panel-based system operations (docs/spec/kurulum-yonetimi.md §2, §5, §7, K28–K30): a signed client for the host
 * agent (docs/spec/agent-protocol.md), the API-side job record (who, why, approvals; the agent owns execution and
 * state), four-eyes approvals, the read-only backup directory view and the heartbeat preview. Everything is gated
 * by {@code platform.ops.manage} (privileged → MFA) and audited. Public API: {@link net.rdlultra.ops.OpsEvents}.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Operations")
package net.rdlultra.ops;
