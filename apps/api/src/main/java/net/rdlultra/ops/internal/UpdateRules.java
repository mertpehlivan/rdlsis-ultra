package net.rdlultra.ops.internal;

import net.rdlultra.shared.domain.DomainException;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;

/**
 * Pure rules of the update panel (kurulum-yonetimi.md §6, O5): release versions, the weekly maintenance window in the
 * institution's time zone and its validation. The agent re-validates everything it is sent.
 */
final class UpdateRules {

    static final Pattern SEMVER = Pattern.compile("^(0|[1-9]\\d{0,5})\\.(0|[1-9]\\d{0,5})\\.(0|[1-9]\\d{0,5})$");
    static final int MIN_WINDOW_MINUTES = 30;
    static final int MAX_WINDOW_MINUTES = 360;

    private UpdateRules() {
    }

    /** A maintenance window occurrence [start, end). */
    record Window(Instant start, Instant end) {
        boolean contains(Instant t) {
            return !t.isBefore(start) && t.isBefore(end);
        }
    }

    static String version(String v) {
        if (v == null || !SEMVER.matcher(v.strip()).matches()) {
            throw new DomainException.Invalid("invalid_version", "version must be X.Y.Z");
        }
        return v.strip();
    }

    static String channel(String c) {
        if (!"stable".equals(c) && !"lts".equals(c)) {
            throw new DomainException.Invalid("invalid_channel", "channel must be stable or lts");
        }
        return c;
    }

    static ZoneId zone(String tz) {
        try {
            if (tz == null || tz.isBlank() || tz.length() > 64) {
                throw new DateTimeException("empty");
            }
            ZoneId z = ZoneId.of(tz.strip());
            if (!z.getId().contains("/") && !"UTC".equals(z.getId())) {
                throw new DateTimeException("region id required"); // no fixed offsets: the window follows DST
            }
            return z;
        } catch (DateTimeException e) {
            throw new DomainException.Invalid("invalid_time_zone", "timeZone must be an IANA zone such as Europe/Istanbul");
        }
    }

    static LocalTime startTime(String hhmm) {
        try {
            LocalTime t = LocalTime.parse(hhmm == null ? "" : hhmm.strip());
            if (t.getSecond() != 0 || t.getNano() != 0) {
                throw new DateTimeParseException("seconds", hhmm, 0);
            }
            return t;
        } catch (DateTimeParseException e) {
            throw new DomainException.Invalid("invalid_window", "windowStart must be HH:MM");
        }
    }

    static int day(int d) {
        if (d < 1 || d > 7) {
            throw new DomainException.Invalid("invalid_window", "windowDay must be 1 (Monday) … 7 (Sunday)");
        }
        return d;
    }

    static int minutes(int m) {
        if (m < MIN_WINDOW_MINUTES || m > MAX_WINDOW_MINUTES) {
            throw new DomainException.Invalid("invalid_window", "windowMinutes must be 30–360");
        }
        return m;
    }

    /**
     * The window that contains {@code now}, or else the next one. Weekly on ISO day {@code day} at local {@code start}
     * in {@code zone}, {@code minutes} long; a start inside a DST gap moves forward like {@link ZonedDateTime#of}.
     */
    static Window next(Instant now, int day, LocalTime start, int minutes, ZoneId zone) {
        LocalDate today = now.atZone(zone).toLocalDate();
        for (LocalDate d = today.minusDays(7); !d.isAfter(today.plusDays(8)); d = d.plusDays(1)) {
            if (d.getDayOfWeek().getValue() != day) {
                continue;
            }
            Instant s = ZonedDateTime.of(d, start, zone).toInstant();
            Instant e = s.plus(Duration.ofMinutes(minutes));
            if (e.isAfter(now)) {
                return new Window(s, e);
            }
        }
        throw new IllegalStateException("no window within two weeks"); // unreachable for valid input
    }

    /** The window that contains {@code now}, or null. */
    static Window current(Instant now, int day, LocalTime start, int minutes, ZoneId zone) {
        Window w = next(now, day, start, minutes, zone);
        return w.contains(now) ? w : null;
    }

    /** Numeric X.Y.Z comparison (both valid). */
    static int compare(String a, String b) {
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        for (int i = 0; i < 3; i++) {
            int c = Integer.compare(Integer.parseInt(x[i]), Integer.parseInt(y[i]));
            if (c != 0) {
                return c;
            }
        }
        return 0;
    }

    static boolean valid(String v) {
        return v != null && SEMVER.matcher(v).matches();
    }
}
