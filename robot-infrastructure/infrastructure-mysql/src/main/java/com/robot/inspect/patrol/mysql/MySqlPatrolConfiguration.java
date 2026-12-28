package com.robot.inspect.patrol.mysql;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
public class MySqlPatrolConfiguration {
    @Bean
    public MySqlPatrolRecords mySqlPatrolRecords(JdbcTemplate jdbc) {
        return new MySqlPatrolRecords(jdbc);
    }

    @Bean
    public MySqlPatrolRepository mySqlPatrolRepository(JdbcTemplate jdbc) {
        return new MySqlPatrolRepository(jdbc);
    }
}
