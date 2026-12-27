package com.robot.inspect.alarm.rest;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@Import(AlarmController.class)
public class AlarmWebConfiguration {
}
