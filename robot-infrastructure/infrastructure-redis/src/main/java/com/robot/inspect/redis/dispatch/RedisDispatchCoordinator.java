package com.robot.inspect.redis.dispatch;

import com.robot.inspect.command.application.DispatchCoordinator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

public class RedisDispatchCoordinator implements DispatchCoordinator {
    private static final Logger LOG = LoggerFactory.getLogger(RedisDispatchCoordinator.class);
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>("""
            if redis.call('get',KEYS[1]) == ARGV[1] then
                return redis.call('del',KEYS[1])
            end
            return 0
            """, Long.class);
    private final StringRedisTemplate redis;
    private final ThreadLocal<String> owners = new ThreadLocal<>();

    public RedisDispatchCoordinator(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public boolean lock(String taskId) {
        String key = "robot:dispatch:" + taskId;
        String owner = UUID.randomUUID().toString();
        try {
            boolean acquired = Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, owner, Duration.ofSeconds(5)));
            if (acquired) owners.set(owner);
            return acquired;
        } catch (DataAccessException unavailable) {
            LOG.warn("Dispatch coordination unavailable taskId={}", taskId);
            return true;
        }
    }

    @Override
    public void unlock(String taskId) {
        String owner = owners.get();
        owners.remove();
        if (owner == null) return;
        try {
            redis.execute(RELEASE, List.of("robot:dispatch:" + taskId), owner);
        } catch (DataAccessException unavailable) {
            LOG.warn("Dispatch coordination release deferred taskId={}", taskId);
        }
    }
}
