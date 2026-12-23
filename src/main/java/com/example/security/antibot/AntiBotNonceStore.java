package com.example.security.antibot;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存 nonce：登记后一次性消费，防重放。
 */
@Component
public class AntiBotNonceStore {

    private final ConcurrentHashMap<String, Long> issued = new ConcurrentHashMap<>();

    public void issue(String nonce, long expireAtEpochMs) {
        if (nonce == null || nonce.isBlank()) {
            return;
        }
        issued.put(nonce, expireAtEpochMs);
    }

    /** @return true 若 nonce 存在且未过期并已删除（首次使用） */
    public boolean consume(String nonce) {
        if (nonce == null || nonce.isBlank()) {
            return false;
        }
        Long exp = issued.remove(nonce);
        if (exp == null) {
            return false;
        }
        return exp >= System.currentTimeMillis();
    }

    public boolean isIssued(String nonce) {
        if (nonce == null || nonce.isBlank()) {
            return false;
        }
        Long exp = issued.get(nonce);
        return exp != null && exp >= System.currentTimeMillis();
    }

    @Scheduled(fixedDelayString = "60000")
    public void cleanup() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, Long>> it = issued.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> e = it.next();
            if (e.getValue() == null || e.getValue() < now) {
                it.remove();
            }
        }
    }
}
