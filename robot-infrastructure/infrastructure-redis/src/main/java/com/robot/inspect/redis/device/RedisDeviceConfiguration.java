package com.robot.inspect.redis.device;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "robot.ingress.enabled", havingValue = "true")
public class RedisDeviceConfiguration {
    @Bean
    public RedisDeviceStatus redisDeviceStatus(StringRedisTemplate redis) {
        return new RedisDeviceStatus(redis);
    }
}
