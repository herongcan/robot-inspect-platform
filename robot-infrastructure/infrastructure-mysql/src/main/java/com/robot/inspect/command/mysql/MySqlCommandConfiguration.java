package com.robot.inspect.command.mysql;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
public class MySqlCommandConfiguration {
    @Bean
    public MySqlCommandRepository mySqlCommandRepository(JdbcTemplate jdbc, ObjectMapper json) {
        return new MySqlCommandRepository(jdbc, json);
    }
}
