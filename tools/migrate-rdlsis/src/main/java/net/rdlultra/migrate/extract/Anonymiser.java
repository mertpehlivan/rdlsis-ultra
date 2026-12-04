package net.rdlultra.migrate.extract;

import net.rdlultra.migrate.Text;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic pseudonymisation: HMAC-SHA256(salt, original) selects replacement values, so the
 * same input always yields the same output (co-author names stay consistent across tables and
 * runs with the same salt) while the original cannot be recovered without the salt. Replacement
 * names keep Turkish and Azerbaijani letters so folding/slug logic is exercised.
 */
public final class Anonymiser {

    private static final List<String> GIVEN = List.of("Ayşe", "Fatma", "Zeynep", "Elif", "Şule", "Gülşen", "İpek", "Özlem", "Çiğdem",
            "Ümran", "Merve", "Büşra", "Nihan", "Sevgi", "Ilgın", "Aysel", "Günel", "Lalə", "Mehmet", "Ahmet", "Mustafa", "İsmail",
            "Hüseyin", "Ömer", "Şükrü", "Çağlar", "Oğuz", "Ilgaz", "Ufuk", "Tuğrul", "Barış", "Emre", "Kerem", "Rəşad", "Elçin",
            "Əlövsət", "Ərtoğrul", "Görkem", "Doğan", "Işıl");
    private static final List<String> FAMILY = List.of("Yılmaz", "Kaya", "Demir", "Şahin", "Çelik", "Yıldız", "Yıldırım", "Öztürk",
            "Aydın", "Özdemir", "Arslan", "Doğan", "Kılıç", "Aslan", "Çetin", "Kara", "Koç", "Kurt", "Özkan", "Şimşek", "Polat",
            "Ünal", "Güneş", "Işık", "Erdoğan", "Bulut", "Karataş", "Tekin", "Uğur", "Gündoğdu", "Əliyev", "Məmmədova", "Həsənli",
            "Quliyeva", "İsmayılov", "Çağlayan", "Ilıcak", "İnönü", "Sarıgül", "Tuğcu");

    private final byte[] salt;
    private final Map<String, String[]> nameCache = new HashMap<>();
    private final Set<String> slugs = new HashSet<>();

    public Anonymiser(String salt) {
        this.salt = salt.getBytes(StandardCharsets.UTF_8);
    }

    public byte[] hmac(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(salt, "HmacSHA256"));
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private int pick(String domain, String value, int bound, int offset) {
        byte[] h = hmac(domain + "\u0000" + value);
        int v = ((h[offset] & 0xFF) << 16) | ((h[offset + 1] & 0xFF) << 8) | (h[offset + 2] & 0xFF);
        return v % bound;
    }

    public String digits(String domain, String value, int n) {
        byte[] h = hmac(domain + "\u0000" + value);
        StringBuilder b = new StringBuilder();
        for (int i = 0; b.length() < n; i++) {
            b.append(Math.abs(h[i % h.length] % 10));
        }
        return b.toString();
    }

    /** Fake {given, family} for a person key (user id, or the folded original name for free-text authors). */
    public String[] name(String key) {
        return nameCache.computeIfAbsent(key, k -> new String[]{GIVEN.get(pick("given", k, GIVEN.size(), 0)),
                FAMILY.get(pick("family", k, FAMILY.size(), 3))});
    }

    public String fullName(String key) {
        String[] n = name(key);
        return n[0] + " " + n[1];
    }

    public String email(String key) {
        String[] n = name(key);
        return Text.slugify(n[0], 30).replace("-", "") + "." + Text.slugify(n[1], 30).replace("-", "") + "."
                + digits("email", key, 4) + "@example.invalid";
    }

    public String orcid(String key) {
        return Text.orcidFromDigits("0000" + digits("orcid", key, 11));
    }

    public String scopus(String key) {
        return "5" + digits("scopus", key, 10);
    }

    public String researcherId(String key) {
        String letters = "ABCDEFGHJK";
        return letters.charAt(pick("rid", key, letters.length(), 0)) + "-" + digits("rid", key, 4) + "-20"
                + (10 + pick("ridy", key, 15, 0));
    }

    public String scholar(String key) {
        String abc = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        byte[] h = hmac("scholar\u0000" + key);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            b.append(abc.charAt((h[i] & 0xFF) % abc.length()));
        }
        return b.toString();
    }

    public String phone(String key) {
        return "+90 5" + digits("phone", key, 2) + " 000 " + digits("phone2", key, 4);
    }

    /** bcrypt-shaped placeholder: the real hash never leaves the source; nobody knows a matching password. */
    public String passwordHash(String key) {
        String alphabet = "./ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        byte[] h = hmac("pw\u0000" + key);
        StringBuilder b = new StringBuilder("$2a$10$");
        for (int i = 0; i < 53; i++) {
            b.append(alphabet.charAt((h[i % h.length] & 0xFF ^ i) % alphabet.length()));
        }
        return b.toString();
    }

    /** rdl-sis slug rule (ResearcherProfileService.slugify) for the fake name, kept unique. */
    public String legacySlug(String key) {
        String[] n = name(key);
        String base = java.text.Normalizer.normalize(n[0] + "-" + n[1], java.text.Normalizer.Form.NFD)
                .replaceAll("[\\p{InCombiningDiacriticalMarks}]", "").toLowerCase(Locale.ROOT)
                .replace("ş", "s").replace("ğ", "g").replace("ı", "i").replace("ç", "c").replace("ö", "o").replace("ü", "u")
                .replaceAll("[^a-z0-9\\-]", "-").replaceAll("-+", "-").replaceAll("^-|-$", "");
        String s = base;
        for (int i = 2; !slugs.add(s); i++) {
            s = base + "-" + i;
        }
        return s;
    }
}
