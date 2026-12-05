package net.rdlultra.people;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * KVKK erasure ledger kept OUTSIDE the database (append-only, HMAC-chained JSON Lines file) so that a database
 * restore from a backup taken before an erasure re-applies the erasure. Entries hold only opaque ids and timestamps.
 */
public interface ErasureLedger {

    Status status();

    /**
     * Copies of the previous ledger file that a KEK rotation kept ({@code erasure-ledger.jsonl.pre-<kid>-<epoch>}),
     * oldest first. They only matter until the re-chained ledger is part of a verified backup (O7 retention).
     */
    List<PreCopy> preCopies();

    /** Deletes the copies older than {@code maxAge}, always keeping the newest one; returns the deleted names. */
    List<String> prunePreCopies(Duration maxAge);

    /** One kept copy: file name, modification time, size in bytes. */
    record PreCopy(String name, Instant modifiedAt, long size) {
    }

    /**
     * @param available    the ledger directory exists and is writable (erasures fail while it is not)
     * @param entries      lines in the ledger file
     * @param erasures     distinct persons with an authentic {@code committed} entry
     * @param verified     the whole chain (MACs, sequence, links, head anchor) checked out
     * @param lastEntryAt  timestamp of the last entry; null for an empty ledger
     * @param problem      null when fine; otherwise a short machine-ish text, e.g. "chain broken at entry 17"
     * @param reapplied    erasures re-applied by this instance since start (after a database restore)
     * @param lastReplayAt last replay run of this instance; null before the first run
     */
    record Status(boolean available, long entries, long erasures, boolean verified, Instant lastEntryAt,
                  String problem, long reapplied, Instant lastReplayAt) {
    }
}
