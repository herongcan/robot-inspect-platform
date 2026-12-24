package com.robot.inspect.platform;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = {"robot.ingress.enabled", "robot.command.enabled", "robot.dispatch.enabled"}, havingValue = "true")
class DispatchTicker {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(DispatchTicker.class);
    private final PatrolDispatch dispatch;
    private final org.springframework.data.redis.core.StringRedisTemplate redis;
    private static final org.springframework.data.redis.core.script.DefaultRedisScript<Long> RELEASE =
            new org.springframework.data.redis.core.script.DefaultRedisScript<>("""
                    if redis.call('get',KEYS[1]) == ARGV[1] then
                        return redis.call('del',KEYS[1])
                    end
                    return 0
                    """, Long.class);

    DispatchTicker(PatrolDispatch dispatch, org.springframework.data.redis.core.StringRedisTemplate redis) {
        this.dispatch = dispatch;
        this.redis = redis;
    }

    @Scheduled(fixedDelayString = "${robot.dispatch.poll-ms:500}")
    void assign() {
        for (String id : dispatch.pending()) {
            String lock = "robot:dispatch:" + id;
            String owner = java.util.UUID.randomUUID().toString();
            boolean acquired = false;
            try {
                try {
                    acquired = Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(lock, owner,
                            java.time.Duration.ofSeconds(5)));
                    if (!acquired) {
                        continue;
                    }
                } catch (org.springframework.dao.DataAccessException unavailable) {
                    LOG.warn("Dispatch coordination unavailable taskId={}", id);
                }
                dispatch.assign(id, null);
            } catch (RuntimeException failure) {
                LOG.warn("Dispatch deferred taskId={} reason={}", id, failure.getClass().getSimpleName());
            } finally {
                if (acquired) {
                    try {
                        redis.execute(RELEASE, java.util.List.of(lock), owner);
                    } catch (org.springframework.dao.DataAccessException unavailable) {
                        LOG.warn("Dispatch coordination release deferred taskId={}", id);
                    }
                }
            }
        }
    }
}
