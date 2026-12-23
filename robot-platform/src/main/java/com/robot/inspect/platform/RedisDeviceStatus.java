package com.robot.inspect.platform;

import com.robot.inspect.device.DeviceStatus;
import com.robot.inspect.device.DeviceStatus.State;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;
import java.util.Optional;

@Component
@ConditionalOnProperty(name = "robot.ingress.enabled", havingValue = "true")
final class RedisDeviceStatus implements DeviceStatus.Cache {
    private static final Logger LOG = LoggerFactory.getLogger(RedisDeviceStatus.class);
    private static final String PREFIX = "robot:status:";
    private static final DefaultRedisScript<Long> STORE = new DefaultRedisScript<>("""
            local current = redis.call('hmget', KEYS[1], 'generation', 'revision')
            if current[1] and (tonumber(current[1]) > tonumber(ARGV[1]) or
                (current[1] == ARGV[1] and tonumber(current[2]) > tonumber(ARGV[2]))) then return 0 end
            redis.call('hset', KEYS[1], 'generation', ARGV[1], 'revision', ARGV[2],
                'sequence', ARGV[3], 'receivedMillis', ARGV[4], 'onlineStatus', 'ONLINE')
            if ARGV[5] == '' then redis.call('hdel', KEYS[1], 'batteryLevel')
            else redis.call('hset', KEYS[1], 'batteryLevel', ARGV[5]) end
            return redis.call('pexpireat', KEYS[1], ARGV[6])
            """, Long.class);
    private final StringRedisTemplate redis;

    RedisDeviceStatus(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @TransactionalEventListener
    public void invalidate(DeviceStatus.AccessChanging event) {
        try {
            redis.delete(PREFIX + event.deviceId());
        } catch (DataAccessException failure) {
            LOG.warn("Status cache invalidation failed deviceId={}", event.deviceId());
        }
    }

    @Override
    public Optional<State> get(String id) {
        try {
            var values = redis.<String, String>opsForHash().entries(PREFIX + id);
            if (values.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new State(Integer.parseInt(values.get("generation")),
                    Long.parseLong(values.get("revision")), Long.parseLong(values.get("sequence")),
                    Long.parseLong(values.get("receivedMillis")), values.containsKey("batteryLevel")
                    ? Integer.valueOf(values.get("batteryLevel")) : null));
        } catch (DataAccessException | NumberFormatException failure) {
            LOG.warn("Status cache read failed deviceId={}", id);
            return Optional.empty();
        }
    }

    @Override
    public void put(String id, State state, long deadline) {
        try {
            redis.execute(STORE, List.of(PREFIX + id), Integer.toString(state.generation()),
                    Long.toString(state.revision()), Long.toString(state.sequence()), Long.toString(state.received()),
                    state.battery() == null ? "" : state.battery().toString(), Long.toString(deadline));
        } catch (DataAccessException failure) {
            LOG.warn("Status cache write failed deviceId={}", id);
        }
    }
}
