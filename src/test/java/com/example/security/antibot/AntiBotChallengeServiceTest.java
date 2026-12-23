package com.example.security.antibot;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AntiBotChallengeServiceTest {

    private AntiBotProperties properties;
    private AntiBotNonceStore nonceStore;
    private AntiBotChallengeService service;

    @BeforeEach
    void setUp() {
        properties = new AntiBotProperties();
        properties.setHmacSecret("test-secret");
        properties.setTimestampSkewSeconds(300);
        nonceStore = new AntiBotNonceStore();
        service = new AntiBotChallengeService(properties, nonceStore);
    }

    @Test
    void verifySignature_okThenReplayFails() {
        Map<String, Object> ch = service.issueChallenge("sess-1");
        String nonce = String.valueOf(ch.get("nonce"));
        String ts = String.valueOf(ch.get("timestamp"));
        String signToken = String.valueOf(ch.get("signToken"));
        byte[] body = "{\"usernames\":\"a\"}".getBytes(StandardCharsets.UTF_8);
        String bodySha = AntiBotChallengeService.sha256Hex(body);
        String payload = "POST\n/user/batch-add\n" + bodySha + "\n" + nonce + "\n" + ts;
        String sig = AntiBotChallengeService.hmacHex(signToken, payload);

        assertTrue(service.verifySignature("sess-1", "POST", "/user/batch-add", body, nonce, ts, sig));
        assertFalse(service.verifySignature("sess-1", "POST", "/user/batch-add", body, nonce, ts, sig));
    }

    @Test
    void verifySignature_badUaMaterialRejected() {
        Map<String, Object> ch = service.issueChallenge("sess-1");
        String nonce = String.valueOf(ch.get("nonce"));
        String ts = String.valueOf(ch.get("timestamp"));
        assertFalse(service.verifySignature("sess-1", "POST", "/user/batch-add",
                new byte[0], nonce, ts, "deadbeef"));
    }
}
