package net.rdlultra.ops.internal;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Maintenance window arithmetic (institution time zone, DST) and update parameter validation (O5). */
class UpdateRulesTest {

    static final ZoneId IST = ZoneId.of("Europe/Istanbul");
    static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

    @Test
    void nextWindowIsSundayThreeInTheInstitutionZone() {
        // Friday 2026-12-04 12:00 UTC → Sunday 2026-12-06 03:00 Istanbul (UTC+3) = 00:00 UTC
        UpdateRules.Window w = UpdateRules.next(Instant.parse("2026-12-04T12:00:00Z"), 7, LocalTime.of(3, 0), 120, IST);
        assertThat(w.start()).isEqualTo(Instant.parse("2026-12-06T00:00:00Z"));
        assertThat(w.end()).isEqualTo(Instant.parse("2026-12-06T02:00:00Z"));
        assertThat(UpdateRules.current(Instant.parse("2026-12-04T12:00:00Z"), 7, LocalTime.of(3, 0), 120, IST)).isNull();
        // inside the window: that window; at its end: next week's
        assertThat(UpdateRules.current(Instant.parse("2026-12-06T01:00:00Z"), 7, LocalTime.of(3, 0), 120, IST))
                .isEqualTo(w);
        assertThat(UpdateRules.next(Instant.parse("2026-12-06T02:00:00Z"), 7, LocalTime.of(3, 0), 120, IST).start())
                .isEqualTo(Instant.parse("2026-12-13T00:00:00Z"));
        // a window that crosses midnight (Saturday 23:30, 2 h) still contains Sunday 01:00 local
        assertThat(UpdateRules.current(Instant.parse("2026-12-05T22:00:00Z"), 6, LocalTime.of(23, 30), 120, IST)).isNotNull();
    }

    @Test
    void windowFollowsDaylightSavingTime() {
        // Berlin: 2027-03-28 is the spring change (02:00 → 03:00); a 02:30 start moves to 03:30 CEST = 01:30 UTC
        UpdateRules.Window gap = UpdateRules.next(Instant.parse("2027-03-27T12:00:00Z"), 7, LocalTime.of(2, 30), 60, BERLIN);
        assertThat(gap.start()).isEqualTo(Instant.parse("2027-03-28T01:30:00Z"));
        // the week before (CET) 03:00 local = 02:00 UTC, the week after (CEST) 03:00 local = 01:00 UTC
        assertThat(UpdateRules.next(Instant.parse("2027-03-20T12:00:00Z"), 7, LocalTime.of(3, 0), 60, BERLIN).start())
                .isEqualTo(Instant.parse("2027-03-21T02:00:00Z"));
        assertThat(UpdateRules.next(Instant.parse("2027-03-29T12:00:00Z"), 7, LocalTime.of(3, 0), 60, BERLIN).start())
                .isEqualTo(Instant.parse("2027-04-04T01:00:00Z"));
    }

    @Test
    void validation() {
        assertThat(UpdateRules.version(" 1.10.0 ")).isEqualTo("1.10.0");
        for (String bad : new String[]{"1.2", "v1.2.3", "01.2.3", "1.2.3-rc1", "1.2.3;rm", ""}) {
            assertThatThrownBy(() -> UpdateRules.version(bad)).hasFieldOrPropertyWithValue("code", "invalid_version");
        }
        assertThat(UpdateRules.compare("1.10.0", "1.9.9")).isPositive();
        assertThat(UpdateRules.compare("1.2.3", "1.2.3")).isZero();
        assertThat(UpdateRules.channel("lts")).isEqualTo("lts");
        assertThatThrownBy(() -> UpdateRules.channel("beta")).hasFieldOrPropertyWithValue("code", "invalid_channel");
        assertThat(UpdateRules.zone("Asia/Baku").getId()).isEqualTo("Asia/Baku");
        assertThat(UpdateRules.zone("UTC").getId()).isEqualTo("UTC");
        for (String bad : new String[]{"+03:00", "GMT+3", "Mars/Olympus", "", "../../etc"}) {
            assertThatThrownBy(() -> UpdateRules.zone(bad)).hasFieldOrPropertyWithValue("code", "invalid_time_zone");
        }
        assertThat(UpdateRules.startTime("03:00")).isEqualTo(LocalTime.of(3, 0));
        assertThatThrownBy(() -> UpdateRules.startTime("3 am")).hasFieldOrPropertyWithValue("code", "invalid_window");
        assertThatThrownBy(() -> UpdateRules.startTime("03:00:30")).hasFieldOrPropertyWithValue("code", "invalid_window");
        assertThatThrownBy(() -> UpdateRules.day(0)).hasFieldOrPropertyWithValue("code", "invalid_window");
        assertThatThrownBy(() -> UpdateRules.minutes(20)).hasFieldOrPropertyWithValue("code", "invalid_window");
        assertThatThrownBy(() -> UpdateRules.minutes(361)).hasFieldOrPropertyWithValue("code", "invalid_window");
    }
}
