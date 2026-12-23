package com.example.security.antibot;

import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 生成短期 signToken（派生自服务端密钥，非主密钥下发）并验签。
 */
@Service
public class AntiBotChallengeService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final AntiBotProperties properties;
    private final AntiBotNonceStore nonceStore;

    public AntiBotChallengeService(AntiBotProperties properties, AntiBotNonceStore nonceStore) {
        this.properties = properties;
        this.nonceStore = nonceStore;
    }

    public Map<String, Object> issueChallenge(String sessionId) {
        String sid = StringUtils.hasText(sessionId) ? sessionId : "anon";
        String nonce = UUID.randomUUID().toString().replace("-", "") + randomHex(8);
        long ts = System.currentTimeMillis() / 1000L;
        String signToken = deriveSignToken(sid, nonce, ts);
        long expireAt = System.currentTimeMillis() + properties.getTimestampSkewSeconds() * 1000L;
        nonceStore.issue(nonce, expireAt);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("nonce", nonce);
        out.put("timestamp", ts);
        out.put("signToken", signToken);
        out.put("expiresIn", properties.getTimestampSkewSeconds());
        out.put("recaptchaSiteKey", nullToEmpty(properties.getRecaptchaSiteKey()));
        out.put("recaptchaV2SiteKey", nullToEmpty(properties.getRecaptchaV2SiteKey()));
        out.put("enabled", properties.isEnabled());
        return out;
    }

    public String deriveSignToken(String sessionId, String nonce, long timestamp) {
        String material = sessionId + "|" + nonce + "|" + timestamp;
        return hmacHex(properties.getHmacSecret(), material);
    }

    public boolean verifySignature(String sessionId,
                                   String method,
                                   String path,
                                   byte[] bodyBytes,
                                   String nonce,
                                   String timestampHeader,
                                   String signature) {
        if (!StringUtils.hasText(nonce) || !StringUtils.hasText(timestampHeader) || !StringUtils.hasText(signature)) {
            return false;
        }
        long ts;
        try {
            ts = Long.parseLong(timestampHeader.trim());
        } catch (NumberFormatException e) {
            return false;
        }
        long now = System.currentTimeMillis() / 1000L;
        if (Math.abs(now - ts) > properties.getTimestampSkewSeconds()) {
            return false;
        }
        if (!nonceStore.consume(nonce)) {
            return false;
        }
        String signToken = deriveSignToken(sessionId == null ? "anon" : sessionId, nonce, ts);
        String bodySha = sha256Hex(bodyBytes == null ? new byte[0] : bodyBytes);
        String payload = (method == null ? "" : method.toUpperCase())
                + "\n" + (path == null ? "" : path)
                + "\n" + bodySha
                + "\n" + nonce
                + "\n" + ts;
        String expected = hmacHex(signToken, payload);
        return constantTimeEquals(expected, signature.trim());
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(data == null ? new byte[0] : data));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static String hmacHex(String key, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        byte[] x = a.getBytes(StandardCharsets.UTF_8);
        byte[] y = b.getBytes(StandardCharsets.UTF_8);
        if (x.length != y.length) {
            return false;
        }
        int r = 0;
        for (int i = 0; i < x.length; i++) {
            r |= x[i] ^ y[i];
        }
        return r == 0;
    }

    private static String randomHex(int bytes) {
        byte[] buf = new byte[bytes];
        RANDOM.nextBytes(buf);
        return HexFormat.of().formatHex(buf);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
