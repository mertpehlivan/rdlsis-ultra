package net.rdlultra.shared.crypto;

import java.util.Map;

/**
 * Something keyed with the KEK that is not a sealed database column (O6 KEK rotation): moves itself to the sealing
 * key of {@link MasterKey} when asked. Implemented by the KVKK erasure ledger (re-chain).
 */
public interface KekParticipant {

    /** Label in the rotation report, e.g. {@code erasure-ledger}. */
    String name();

    /** Moves everything to the sealing key; idempotent. Returns counts for the rotation report. */
    Map<String, Object> rekey();
}
