package com.robot.inspect.redis.device;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class RedisDeviceConfigurationTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(RedisDeviceConfiguration.class)
            .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class));

    @Test
    void registersCacheAdapterOnlyWhenIngressIsEnabled() {
        context.withPropertyValues("robot.ingress.enabled=true")
                .run(application -> assertThat(application).hasSingleBean(RedisDeviceStatus.class));
        context.run(application -> assertThat(application).doesNotHaveBean(RedisDeviceStatus.class));
    }
}
