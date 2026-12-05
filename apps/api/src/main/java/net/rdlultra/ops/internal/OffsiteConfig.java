package net.rdlultra.ops.internal;

import net.rdlultra.shared.domain.DomainException;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Offsite target rules (same as the agent's backup.offsite validation): the non-secret target that becomes the job
 * parameter {@code target}, and the credentials that are sealed with the KEK and travel only in the signed job
 * submission's {@code secrets} member.
 */
final class OffsiteConfig {

    private static final Pattern BUCKET = Pattern.compile("^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$");
    private static final Pattern REL_PATH = Pattern.compile("^[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*$");
    private static final Pattern REGION = Pattern.compile("^[a-z0-9-]{0,32}$");
    private static final Pattern HOST = Pattern.compile("^[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?$");
    private static final Pattern USER = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final Pattern HOST_KEY = Pattern.compile(
            "^(ssh-ed25519|ssh-rsa|ecdsa-sha2-nistp256|ecdsa-sha2-nistp384|ecdsa-sha2-nistp521) [A-Za-z0-9+/]{16,1090}={0,2}$");
    private static final Pattern PRINTABLE = Pattern.compile("^[\\x21-\\x7e]{1,256}$");

    private OffsiteConfig() {
    }

    record S3(String endpoint, String region, String bucket, String prefix, Boolean pathStyle) {
    }

    record Sftp(String host, Integer port, String username, String path, String hostKey) {
    }

    record Secrets(String accessKeyId, String secretAccessKey, String password, String privateKey) {
        boolean empty() {
            return blank(accessKeyId) && blank(secretAccessKey) && blank(password) && blank(privateKey);
        }
    }

    /** The agent's {@code target} object; field names as in agent-protocol §5 backup.offsite. */
    static Map<String, Object> target(String kind, S3 s3, Sftp sftp, boolean allowHttp) {
        Map<String, Object> t = new LinkedHashMap<>();
        switch (kind == null ? "" : kind) {
            case "s3" -> {
                if (s3 == null) {
                    throw invalid("s3 settings are required");
                }
                String endpoint = trim(s3.endpoint());
                URI u;
                try {
                    u = new URI(endpoint == null ? "" : endpoint);
                } catch (URISyntaxException e) {
                    throw invalid("endpoint must be an https URL");
                }
                boolean schemeOk = "https".equals(u.getScheme()) || (allowHttp && "http".equals(u.getScheme()));
                if (!schemeOk || u.getHost() == null || !HOST.matcher(u.getHost()).matches() || u.getUserInfo() != null
                        || u.getRawQuery() != null || u.getRawFragment() != null
                        || (u.getRawPath() != null && !u.getRawPath().isEmpty() && !"/".equals(u.getRawPath()))
                        || endpoint.length() > 255) {
                    throw invalid("endpoint must be an https URL with a host name and no path, user or query");
                }
                String region = trim(s3.region());
                if (region != null && !REGION.matcher(region).matches()) {
                    throw invalid("region is malformed");
                }
                String bucket = trim(s3.bucket());
                if (bucket == null || !BUCKET.matcher(bucket).matches()) {
                    throw invalid("bucket is not a valid bucket name");
                }
                String prefix = trim(s3.prefix());
                if (prefix != null && !relPath(prefix)) {
                    throw invalid("prefix must be a relative path of letters, digits, '.', '_', '-' and '/'");
                }
                t.put("kind", "s3");
                t.put("endpoint", endpoint.endsWith("/") ? endpoint.substring(0, endpoint.length() - 1) : endpoint);
                if (region != null) {
                    t.put("region", region);
                }
                t.put("bucket", bucket);
                if (prefix != null) {
                    t.put("prefix", prefix);
                }
                if (Boolean.TRUE.equals(s3.pathStyle())) {
                    t.put("pathStyle", true);
                }
            }
            case "sftp" -> {
                if (sftp == null) {
                    throw invalid("sftp settings are required");
                }
                String host = trim(sftp.host());
                if (host == null || !HOST.matcher(host).matches()) {
                    throw invalid("host must be a host name or IPv4 address");
                }
                int port = sftp.port() == null ? 22 : sftp.port();
                if (port < 1 || port > 65535) {
                    throw invalid("port must be 1–65535");
                }
                String user = trim(sftp.username());
                if (user == null || !USER.matcher(user).matches()) {
                    throw invalid("username is malformed");
                }
                String path = trim(sftp.path());
                if (path == null || !(relPath(path) || (path.startsWith("/") && relPath(path.substring(1))))) {
                    throw invalid("path must be a path of letters, digits, '.', '_', '-' and '/'");
                }
                String hostKey = trim(sftp.hostKey());
                if (hostKey == null || !HOST_KEY.matcher(hostKey).matches()) {
                    throw invalid("hostKey must be the server's public host key (\"ssh-ed25519 AAAA…\"); it is pinned");
                }
                t.put("kind", "sftp");
                t.put("host", host);
                t.put("port", port);
                t.put("username", user);
                t.put("path", path);
                t.put("hostKey", hostKey);
            }
            default -> throw invalid("kind must be s3 or sftp");
        }
        return t;
    }

    /** Validated credentials for the kind; null members are left out. */
    static Map<String, String> secrets(String kind, Secrets s) {
        Map<String, String> out = new LinkedHashMap<>();
        if ("s3".equals(kind)) {
            put(out, "accessKeyId", printable(s.accessKeyId(), "accessKeyId"));
            put(out, "secretAccessKey", printable(s.secretAccessKey(), "secretAccessKey"));
            if (!out.containsKey("accessKeyId") || !out.containsKey("secretAccessKey")) {
                throw new DomainException.Invalid("offsite_secrets_required", "An s3 target needs accessKeyId and secretAccessKey");
            }
        } else {
            put(out, "password", printable(s.password(), "password"));
            String key = s.privateKey() == null || s.privateKey().isBlank() ? null : s.privateKey().strip() + "\n";
            if (key != null && (key.length() > 16384 || !key.startsWith("-----BEGIN ") || key.indexOf('\\') >= 0
                    || key.indexOf('\0') >= 0)) {
                throw invalid("privateKey must be a PEM private key");
            }
            put(out, "privateKey", key);
            if (out.isEmpty()) {
                throw new DomainException.Invalid("offsite_secrets_required", "An sftp target needs a password or a private key");
            }
        }
        return out;
    }

    private static String printable(String v, String name) {
        if (v == null || v.isEmpty()) {
            return null;
        }
        if (!PRINTABLE.matcher(v).matches()) {
            throw invalid(name + " must be 1–256 printable characters without spaces");
        }
        return v;
    }

    private static void put(Map<String, String> m, String k, String v) {
        if (v != null) {
            m.put(k, v);
        }
    }

    private static boolean relPath(String p) {
        if (p.length() > 200 || !REL_PATH.matcher(p).matches()) {
            return false;
        }
        for (String seg : p.split("/")) {
            if (seg.equals(".") || seg.equals("..")) {
                return false;
            }
        }
        return true;
    }

    private static String trim(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static DomainException.Invalid invalid(String msg) {
        return new DomainException.Invalid("invalid_offsite_target", msg);
    }
}
