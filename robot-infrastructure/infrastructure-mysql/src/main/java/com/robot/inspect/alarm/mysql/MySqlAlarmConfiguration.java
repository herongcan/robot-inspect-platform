package com.robot.inspect.alarm.mysql;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
public class MySqlAlarmConfiguration {
    @Bean
    public MySqlAlarmRepository mySqlAlarmRepository(JdbcTemplate jdbc) {
        return new MySqlAlarmRepository(jdbc);
    }
}
