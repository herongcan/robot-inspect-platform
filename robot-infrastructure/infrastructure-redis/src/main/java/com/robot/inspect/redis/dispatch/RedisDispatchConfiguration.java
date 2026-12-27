package com.robot.inspect.redis.dispatch;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration(proxyBeanMethods = false)
public class RedisDispatchConfiguration {
    @Bean
    public RedisDispatchCoordinator redisDispatchCoordinator(StringRedisTemplate redis) {
        return new RedisDispatchCoordinator(redis);
    }
}
