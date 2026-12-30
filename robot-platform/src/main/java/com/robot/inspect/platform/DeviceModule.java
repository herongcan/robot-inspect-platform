package com.robot.inspect.platform;

import com.robot.inspect.common.device.DeviceBroker;
import com.robot.inspect.device.DeviceStatus;
import com.robot.inspect.device.mysql.MySqlDeviceConfiguration;
import com.robot.inspect.mqtt.EmqxDeviceBroker;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.net.URI;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "EMQX_DASHBOARD_PASSWORD")
@EnableScheduling
@ComponentScan("com.robot.inspect.device")
@Import(MySqlDeviceConfiguration.class)
class DeviceModule {
    @Bean
    MeterBinder deviceAvailabilityMetrics(DeviceStatus status) {
        return registry -> {
            registry.gauge("robot.devices.online", status, value -> {
                try {
                    return value.availability().online();
                } catch (RuntimeException unavailable) {
                    return Double.NaN;
                }
            });
            registry.gauge("robot.devices.offline", status, value -> {
                try {
                    return value.availability().offline();
                } catch (RuntimeException unavailable) {
                    return Double.NaN;
                }
            });
        };
    }

    @Bean
    DeviceBroker deviceBroker(Environment env) {
        String endpoint = env.getProperty("ROBOT_EMQX_URL",
                "http://127.0.0.1:" + env.getProperty("EMQX_API_PORT", "18083"));
        return new EmqxDeviceBroker(URI.create(endpoint), env.getProperty("ROBOT_EMQX_USER", "admin"),
                env.getRequiredProperty("EMQX_DASHBOARD_PASSWORD"));
    }
}
