package com.robot.inspect.telemetry.mysql;

import com.robot.inspect.telemetry.application.UplinkReceiptRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"robot.ingress.enabled", "robot.uplink.full"}, havingValue = "true")
public class MySqlUplinkConfiguration {
    @Bean
    UplinkReceiptRepository uplinkReceipts(JdbcTemplate jdbc) {
        return new MySqlUplinkReceiptRepository(jdbc);
    }
}
