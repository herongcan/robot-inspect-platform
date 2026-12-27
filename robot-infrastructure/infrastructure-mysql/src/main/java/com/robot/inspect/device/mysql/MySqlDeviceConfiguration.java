package com.robot.inspect.device.mysql;

import com.robot.inspect.device.DeviceStatusRepository;
import com.robot.inspect.device.DeviceStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;

@Configuration(proxyBeanMethods = false)
public class MySqlDeviceConfiguration {
    @Bean
    public DeviceStore deviceStore(JdbcTemplate jdbc, Clock clock,
                                   @Value("${robot.heartbeat.timeout-seconds:30}") long timeoutSeconds) {
        return new MySqlDeviceStore(jdbc, clock, timeoutSeconds);
    }

    @Bean
    public DeviceStatusRepository deviceStatusRepository(JdbcTemplate jdbc) {
        return new MySqlDeviceStatusRepository(jdbc);
    }
}
