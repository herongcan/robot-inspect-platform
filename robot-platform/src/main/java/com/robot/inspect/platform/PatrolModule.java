package com.robot.inspect.platform;

import com.robot.inspect.patrol.mysql.MySqlPatrolConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ComponentScan("com.robot.inspect.patrol.application")
@Import(MySqlPatrolConfiguration.class)
class PatrolModule {
}
