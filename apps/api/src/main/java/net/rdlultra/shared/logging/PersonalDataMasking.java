package net.rdlultra.shared.logging;

import org.springframework.boot.json.JsonWriter;
import org.springframework.boot.logging.structured.StructuredLoggingJsonMembersCustomizer;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Structured-log customizer (prod: {@code logging.structured.json.customizer}): masks personal data in every
 * string value of a log event (message, exception message, stack trace) — PLAN §13 "loglarda kişisel veri
 * maskeleme". E-mail addresses keep the first character and the domain; Turkish identity numbers (TC kimlik,
 * 11 digits with the official checksum) and any other standalone 11-digit number are removed entirely. ORCID iDs and UUIDs are left intact.
 */
public class PersonalDataMasking implements StructuredLoggingJsonMembersCustomizer<Object> {

    private static final Pattern EMAIL = Pattern.compile("([A-Za-z0-9._%+-])[A-Za-z0-9._%+-]*@([A-Za-z0-9.-]+\\.[A-Za-z]{2,})");
    private static final Pattern ELEVEN_DIGITS = Pattern.compile("(?<![\\d-])([1-9]\\d{10})(?![\\d-])");

    @Override
    public void customize(JsonWriter.Members<Object> members) {
        members.applyingValueProcessor(JsonWriter.ValueProcessor.of(String.class, PersonalDataMasking::mask));
    }

    public static String mask(String s) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        String out = EMAIL.matcher(s).replaceAll("$1***@$2");
        Matcher m = ELEVEN_DIGITS.matcher(out);
        StringBuilder b = new StringBuilder();
        while (m.find()) {
            // conservative: every standalone 11-digit number is masked (a TC kimlik number must never be logged)
            m.appendReplacement(b, isTcKimlik(m.group(1)) ? "[TCKN]" : "[11-DIGITS]");
        }
        m.appendTail(b);
        return b.toString();
    }

    /** Official TC kimlik checksum (digits 10 and 11). */
    static boolean isTcKimlik(String n) {
        int[] d = n.chars().map(c -> c - '0').toArray();
        if (d.length != 11 || d[0] == 0) {
            return false;
        }
        int odd = d[0] + d[2] + d[4] + d[6] + d[8];
        int even = d[1] + d[3] + d[5] + d[7];
        int d10 = Math.floorMod(odd * 7 - even, 10);
        int sum10 = 0;
        for (int i = 0; i < 10; i++) {
            sum10 += d[i];
        }
        return d[9] == d10 && d[10] == sum10 % 10;
    }
}
