package net.rdlultra.people.internal;

import net.rdlultra.IntegrationTest;
import net.rdlultra.people.ErasureLedger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** O4 acceptance: erase after backup → restore database → the erasure is re-applied from the ledger. */
@IntegrationTest
class ErasureLedgerFlowTest {

    @Autowired
    PeopleService people;
    @Autowired
    FileErasureLedger ledger;
    @Autowired
    ErasureLedger publicLedger;
    @Autowired
    ErasureLedgerJobs jobs;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PlatformTransactionManager txManager;

    private UUID newPerson(String given, String family) {
        String mail = given.toLowerCase(java.util.Locale.ROOT) + "." + UUID.randomUUID() + "@example.org";
        return people.create(new PeopleService.PersonData(given, family, null, null, mail, null, null, null, null,
                false, null), null, null, null).getId();
    }

    private List<FileErasureLedger.Op> opsOf(UUID id) {
        return ledger.entries().stream().filter(e -> e.personId().equals(id)).map(FileErasureLedger.Entry::op).toList();
    }

    private Map<String, Object> row(UUID id) {
        return jdbc.queryForMap("select given_name, family_name, email, slug, status, deleted_at from person where id = ?", id);
    }

    @Test
    void erasureWritesIntentThenCommittedWithoutPersonalData() throws Exception {
        UUID id = newPerson("Ayşe", "Karabulutoğlu");
        people.erase(id, "KVKK talebi: Ayşe Karabulutoğlu");

        assertThat(opsOf(id)).containsExactly(FileErasureLedger.Op.INTENT, FileErasureLedger.Op.COMMITTED);
        assertThat(row(id).get("status")).isEqualTo("ERASED");
        String content = Files.readString(ledger.directory().resolve(FileErasureLedger.FILE));
        assertThat(content).contains("person:" + id).doesNotContain("Ayşe").doesNotContain("Karabulut")
                .doesNotContain("example.org").doesNotContain("KVKK talebi");
        ErasureLedger.Status s = publicLedger.status();
        assertThat(s.available()).isTrue();
        assertThat(s.verified()).isTrue();
        assertThat(s.problem()).isNull();
        assertThat(s.erasures()).isGreaterThanOrEqualTo(1);
        assertThat(s.lastEntryAt()).isNotNull();
    }

    @Test
    void restoredPersonIsErasedAgain() {
        UUID id = newPerson("Leyla", "Məmmədova");
        Map<String, Object> before = row(id);
        people.erase(id, "KVKK");
        assertThat(row(id).get("family_name")).isEqualTo("—");

        // database restore from a backup taken before the erasure
        jdbc.update("update person set given_name = ?, family_name = ?, email = ?, slug = ?, status = 'ACTIVE', "
                        + "deleted_at = null where id = ?", before.get("given_name"), before.get("family_name"),
                before.get("email"), before.get("slug"), id);
        assertThat(people.storedStatus(id)).contains(Person.Status.ACTIVE);
        long entriesBefore = ledger.entries().size();
        long reappliedBefore = publicLedger.status().reapplied();

        ErasureLedgerJobs.Result r = jobs.run(Duration.ofMinutes(5));

        assertThat(r.reapplied()).isGreaterThanOrEqualTo(1);
        assertThat(r.failed()).isZero();
        Map<String, Object> after = row(id);
        assertThat(after.get("status")).isEqualTo("ERASED");
        assertThat(after.get("family_name")).isEqualTo("—");
        assertThat(after.get("email")).isNull();
        assertThat(after.get("deleted_at")).isNotNull();
        // re-application writes no ledger entries (no loops) but is audited as a system action
        assertThat(ledger.entries()).hasSize((int) entriesBefore);
        Integer audited = jdbc.queryForObject("select count(*) from audit_event where action = 'person.erase' and "
                + "entity_id = ? and reason = 'KVKK erasure re-applied after restore' and actor_user_id is null",
                Integer.class, id.toString());
        assertThat(audited).isEqualTo(1);
        ErasureLedger.Status s = publicLedger.status();
        assertThat(s.reapplied()).isGreaterThan(reappliedBefore);
        assertThat(s.lastReplayAt()).isNotNull();

        // idempotent: a second run leaves the (already erased) person alone
        jobs.run(Duration.ofMinutes(5));
        Integer again = jdbc.queryForObject("select count(*) from audit_event where action = 'person.erase' and "
                + "entity_id = ? and reason = 'KVKK erasure re-applied after restore'", Integer.class, id.toString());
        assertThat(again).isEqualTo(1);
    }

    @Test
    void committedEntryOfAnUnerasedPersonIsApplied() {
        UUID id = newPerson("Rauf", "Hüseynov");
        ledger.append(FileErasureLedger.Op.INTENT, id);
        ledger.append(FileErasureLedger.Op.COMMITTED, id);
        jobs.run(Duration.ofMinutes(5));
        assertThat(row(id).get("status")).isEqualTo("ERASED");
        // a person missing from the database (hard-deleted / not in the restored backup) is skipped
        UUID ghost = UUID.randomUUID();
        ledger.append(FileErasureLedger.Op.INTENT, ghost);
        ledger.append(FileErasureLedger.Op.COMMITTED, ghost);
        assertThat(jobs.run(Duration.ofMinutes(5)).failed()).isZero();
    }

    @Test
    void rolledBackErasureIsRecordedAsAborted() {
        UUID id = newPerson("Kemal", "Durmaz");
        TransactionTemplate tx = new TransactionTemplate(txManager);
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            people.erase(id, "KVKK");
            throw new IllegalStateException("simulated failure after the erasure");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(opsOf(id)).containsExactly(FileErasureLedger.Op.INTENT, FileErasureLedger.Op.ABORTED);
        assertThat(row(id).get("status")).isEqualTo("ACTIVE");
        assertThat(ledger.inFlight(id)).isFalse();
        // an aborted erasure is not replayed
        jobs.run(Duration.ofMinutes(5));
        assertThat(row(id).get("status")).isEqualTo("ACTIVE");
    }

    @Test
    void openIntentsAreReconciledWithTheDatabase() {
        UUID kept = newPerson("Nərgiz", "Əlizadə");
        ledger.append(FileErasureLedger.Op.INTENT, kept);
        UUID erased = newPerson("Orhan", "Yıldırım");
        people.erase(erased, "KVKK");
        ledger.append(FileErasureLedger.Op.INTENT, erased); // e.g. the committed entry of a retry was lost in a crash

        // within the grace period an open intent may belong to a running erasure on another replica
        jobs.run(Duration.ofHours(1));
        assertThat(opsOf(kept)).containsExactly(FileErasureLedger.Op.INTENT);

        ErasureLedgerJobs.Result r = jobs.run(Duration.ZERO);
        assertThat(r.aborted()).isGreaterThanOrEqualTo(1);
        assertThat(r.committed()).isGreaterThanOrEqualTo(1);
        assertThat(opsOf(kept)).containsExactly(FileErasureLedger.Op.INTENT, FileErasureLedger.Op.ABORTED);
        assertThat(opsOf(erased)).containsExactly(FileErasureLedger.Op.INTENT, FileErasureLedger.Op.COMMITTED,
                FileErasureLedger.Op.INTENT, FileErasureLedger.Op.COMMITTED);
        assertThat(row(kept).get("status")).isEqualTo("ACTIVE");
        assertThat(publicLedger.status().problem()).isNull();
    }
}
