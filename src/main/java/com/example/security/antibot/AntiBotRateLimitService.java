package com.example.security.antibot;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * role=1 写操作滑动窗口限流 + 连续触限冻结。
 */
@Service
public class AntiBotRateLimitService {

    private static final Logger log = LoggerFactory.getLogger(AntiBotRateLimitService.class);

    private final AntiBotProperties properties;
    private final ConcurrentHashMap<Long, ArrayDeque<Long>> writesByUser = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, ArrayDeque<Long>> strikeWindowsByUser = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Long> freezeUntilMs = new ConcurrentHashMap<>();

    public AntiBotRateLimitService(AntiBotProperties properties) {
        this.properties = properties;
    }

    public boolean isFrozen(Long userId) {
        if (userId == null) {
            return false;
        }
        Long until = freezeUntilMs.get(userId);
        if (until == null) {
            return false;
        }
        if (until < System.currentTimeMillis()) {
            freezeUntilMs.remove(userId, until);
            return false;
        }
        return true;
    }

    public long freezeRemainingSeconds(Long userId) {
        if (userId == null) {
            return 0;
        }
        Long until = freezeUntilMs.get(userId);
        if (until == null) {
            return 0;
        }
        long rem = (until - System.currentTimeMillis() + 999) / 1000;
        return Math.max(0, rem);
    }

    /**
     * 记录一次写尝试。
     * @return null 表示放行；否则为建议 Retry-After 秒数
     */
    public Integer recordAndCheck(Long userId) {
        if (userId == null || !properties.isRateLimitEnabled()) {
            return null;
        }
        if (isFrozen(userId)) {
            return (int) Math.max(1, freezeRemainingSeconds(userId));
        }

        long now = System.currentTimeMillis();
        long windowStart = now - 60_000L;
        ArrayDeque<Long> q = writesByUser.computeIfAbsent(userId, id -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && q.peekFirst() < windowStart) {
                q.pollFirst();
            }
            if (q.size() >= properties.getWritesPerMinute()) {
                recordStrike(userId, now);
                log.warn("anti-bot rate limit hit userId={} count={} perMinute={}",
                        userId, q.size(), properties.getWritesPerMinute());
                return 60;
            }
            q.addLast(now);
        }
        return null;
    }

    /** 当前 1 分钟内写次数（含本次前），用于 CAPTCHA 高频触发 */
    public int writesInLastMinute(Long userId) {
        if (userId == null) {
            return 0;
        }
        ArrayDeque<Long> q = writesByUser.get(userId);
        if (q == null) {
            return 0;
        }
        long windowStart = System.currentTimeMillis() - 60_000L;
        synchronized (q) {
            while (!q.isEmpty() && q.peekFirst() < windowStart) {
                q.pollFirst();
            }
            return q.size();
        }
    }

    private void recordStrike(Long userId, long now) {
        long windowStart = now - 60_000L * Math.max(1, properties.getRateLimitStrikeWindows());
        ArrayDeque<Long> strikes = strikeWindowsByUser.computeIfAbsent(userId, id -> new ArrayDeque<>());
        synchronized (strikes) {
            // 每个自然分钟窗口最多记一次 strike
            long minuteBucket = now / 60_000L;
            boolean already = false;
            for (Long s : strikes) {
                if (s != null && s / 60_000L == minuteBucket) {
                    already = true;
                    break;
                }
            }
            if (!already) {
                strikes.addLast(now);
            }
            while (!strikes.isEmpty() && strikes.peekFirst() < windowStart) {
                strikes.pollFirst();
            }
            if (strikes.size() >= properties.getRateLimitStrikeWindows()) {
                long until = now + properties.getFreezeMinutes() * 60_000L;
                freezeUntilMs.put(userId, until);
                strikes.clear();
                log.warn("anti-bot write freeze userId={} minutes={} untilMs={}",
                        userId, properties.getFreezeMinutes(), until);
            }
        }
    }

    @Scheduled(fixedDelayString = "120000")
    public void cleanup() {
        long now = System.currentTimeMillis();
        long keepWrites = now - 120_000L;
        long keepStrikes = now - 60_000L * Math.max(3, properties.getRateLimitStrikeWindows());
        pruneDequeMap(writesByUser, keepWrites);
        pruneDequeMap(strikeWindowsByUser, keepStrikes);
        Iterator<Map.Entry<Long, Long>> it = freezeUntilMs.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Long> e = it.next();
            if (e.getValue() == null || e.getValue() < now) {
                it.remove();
            }
        }
    }

    private static void pruneDequeMap(ConcurrentHashMap<Long, ArrayDeque<Long>> map, long keepAfter) {
        for (Map.Entry<Long, ArrayDeque<Long>> e : map.entrySet()) {
            ArrayDeque<Long> q = e.getValue();
            if (q == null) {
                continue;
            }
            synchronized (q) {
                while (!q.isEmpty() && q.peekFirst() < keepAfter) {
                    q.pollFirst();
                }
                if (q.isEmpty()) {
                    map.remove(e.getKey(), q);
                }
            }
        }
    }
}
