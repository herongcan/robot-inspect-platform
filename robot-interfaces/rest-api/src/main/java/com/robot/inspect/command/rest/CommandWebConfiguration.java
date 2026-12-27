package com.robot.inspect.command.rest;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@Import(DeviceCommandController.class)
public class CommandWebConfiguration {
}
