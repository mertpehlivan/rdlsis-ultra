package net.rdlultra.ops.internal;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** agent-protocol.md §2: the Java signer must agree byte-for-byte with the agent (pinned reference vector). */
class AgentSignerTest {

    static byte[] referenceKey() {
        byte[] k = new byte[32];
        for (int i = 0; i < k.length; i++) {
            k[i] = (byte) i;
        }
        return k;
    }

    @Test
    void referenceVector() {
        byte[] key = referenceKey();
        assertThat(AgentSigner.keyId(key)).isEqualTo("k-630dcd2966c43366");
        String cq = AgentSigner.canonicalQuery("b=2&a=1&a=0");
        assertThat(cq).isEqualTo("a=0&a=1&b=2");
        byte[] body = "{\"type\":\"backup.run\"}".getBytes(StandardCharsets.UTF_8);
        String sts = AgentSigner.stringToSign(1793961000L, "AAAAAAAAAAAAAAAAAAAAAA", "post", "/v1/jobs", cq, body);
        assertThat(sts).isEqualTo("ULTRA-HMAC-SHA256\n1793961000\nAAAAAAAAAAAAAAAAAAAAAA\nPOST\n/v1/jobs\na=0&a=1&b=2\n"
                + "5d983247992f722dc5a3bd9d2609bbefdcd1767899f06cb9292c5a4cb7ad991f");
        assertThat(AgentSigner.sign(key, sts))
                .isEqualTo("v1=e8a994ca0baeeca84bd4cd28c6f6becc39b6e0a99c8e561124b48b5af2840f37");
        // the full header set for the same request (raw query exactly as sent)
        Map<String, String> h = AgentSigner.headers(key, "POST", "/v1/jobs", "b=2&a=1&a=0", body, 1793961000L,
                "AAAAAAAAAAAAAAAAAAAAAA");
        assertThat(h).containsEntry("X-Ultra-Key-Id", "k-630dcd2966c43366")
                .containsEntry("X-Ultra-Timestamp", "1793961000")
                .containsEntry("X-Ultra-Nonce", "AAAAAAAAAAAAAAAAAAAAAA")
                .containsEntry("X-Ultra-Signature", "v1=e8a994ca0baeeca84bd4cd28c6f6becc39b6e0a99c8e561124b48b5af2840f37");
    }

    @Test
    void emptyBodyHash() {
        assertThat(AgentSigner.stringToSign(1, "n", "GET", "/v1/status", "", new byte[0]))
                .endsWith("\ne3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    }

    @Test
    void canonicalQueryMatchesTheAgent() {
        // the same cases as agent/internal/auth/auth_test.go TestCanonicalQuery
        Map<String, String> cases = new LinkedHashMap<>();
        cases.put("", "");
        cases.put("tail=200&follow=1", "follow=1&tail=200");
        cases.put("a=%41&b", "a=A&b=");
        cases.put("q=a+b", "q=a%2Bb");
        cases.put("q=a%20b&q=a%2Fb", "q=a%20b&q=a%2Fb");
        cases.put("after=0&&limit=500", "after=0&limit=500");
        cases.put("z=%C3%BC", "z=%C3%BC");
        cases.forEach((in, want) -> assertThat(AgentSigner.canonicalQuery(in)).as(in).isEqualTo(want));
        assertThatThrownBy(() -> AgentSigner.canonicalQuery("a=%zz")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void replaySafeHeaders() {
        SecureRandom random = new SecureRandom();
        byte[] key = referenceKey();
        Set<String> nonces = new HashSet<>();
        Set<String> signatures = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            String nonce = AgentSigner.newNonce(random);
            assertThat(nonce).matches("^[A-Za-z0-9_-]{22,64}$");
            nonces.add(nonce);
            signatures.add(AgentSigner.headers(key, "GET", "/v1/status", null, new byte[0], 1793961000L, nonce)
                    .get("X-Ultra-Signature"));
        }
        // a fresh nonce per request: identical requests never produce the same signature (no replayable pair)
        assertThat(nonces).hasSize(200);
        assertThat(signatures).hasSize(200);
        // the signature binds method, path, query, body and time
        String a = AgentSigner.headers(key, "GET", "/v1/jobs", "limit=5", new byte[0], 100, "AAAAAAAAAAAAAAAAAAAAAA")
                .get("X-Ultra-Signature");
        assertThat(AgentSigner.headers(key, "GET", "/v1/jobs", "limit=6", new byte[0], 100, "AAAAAAAAAAAAAAAAAAAAAA")
                .get("X-Ultra-Signature")).isNotEqualTo(a);
        assertThat(AgentSigner.headers(key, "GET", "/v1/jobs", "limit=5", new byte[0], 101, "AAAAAAAAAAAAAAAAAAAAAA")
                .get("X-Ultra-Signature")).isNotEqualTo(a);
        assertThat(AgentSigner.headers(key, "POST", "/v1/jobs", "limit=5", new byte[0], 100, "AAAAAAAAAAAAAAAAAAAAAA")
                .get("X-Ultra-Signature")).isNotEqualTo(a);
    }

    @Test
    void keyDecoding() {
        String padded = Base64.getEncoder().encodeToString(referenceKey());
        assertThat(AgentSigner.decodeKey(padded + "\n")).isEqualTo(referenceKey());
        assertThat(AgentSigner.decodeKey(padded.replace("=", ""))).isEqualTo(referenceKey());
        assertThatThrownBy(() -> AgentSigner.decodeKey(Base64.getEncoder().encodeToString(new byte[16])))
                .hasMessageContaining("too short");
        assertThatThrownBy(() -> AgentSigner.decodeKey("not base64 !")).hasMessageContaining("not base64");
    }
}
