package com.robot.inspect.platform;

import com.robot.inspect.command.application.DeviceCommands;
import com.robot.inspect.command.mysql.MySqlCommandConfiguration;
import com.robot.inspect.patrol.application.PatrolTasks;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@ComponentScan("com.robot.inspect.command.application")
@Import({MySqlCommandConfiguration.class, com.robot.inspect.uplink.api.CommandAuthorization.class,
        com.robot.inspect.uplink.api.CommandDelivery.class, com.robot.inspect.uplink.api.DispatchTicker.class})
class CommandModule {
    @Bean
    MeterBinder commandTaskMetrics(DeviceCommands commands, PatrolTasks tasks) {
        return registry -> {
            FunctionCounter.builder("robot.commands.timeout", commands, value -> {
                try {
                    return value.timeoutCount(false);
                } catch (RuntimeException unavailable) {
                    return Double.NaN;
                }
            }).tag("stage", "puback").register(registry);
            FunctionCounter.builder("robot.commands.timeout", commands, value -> {
                try {
                    return value.timeoutCount(true);
                } catch (RuntimeException unavailable) {
                    return Double.NaN;
                }
            }).tag("stage", "device_ack").register(registry);
            FunctionCounter.builder("robot.tasks.terminal", tasks, value -> {
                try {
                    return value.taskCount("COMPLETED");
                } catch (RuntimeException unavailable) {
                    return Double.NaN;
                }
            }).tag("status", "COMPLETED").register(registry);
            FunctionCounter.builder("robot.tasks.terminal", tasks, value -> {
                try {
                    return value.taskCount("FAILED");
                } catch (RuntimeException unavailable) {
                    return Double.NaN;
                }
            }).tag("status", "FAILED").register(registry);
        };
    }
}
