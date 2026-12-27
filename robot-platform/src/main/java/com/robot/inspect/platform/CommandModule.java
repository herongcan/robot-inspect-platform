package com.robot.inspect.platform;

import com.robot.inspect.command.mysql.MySqlCommandConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@ComponentScan("com.robot.inspect.command.application")
@Import({MySqlCommandConfiguration.class, com.robot.inspect.uplink.api.CommandAuthorization.class,
        com.robot.inspect.uplink.api.CommandDelivery.class, com.robot.inspect.uplink.api.DispatchTicker.class})
class CommandModule {
}
