package com.robot.inspect.patrol.rest;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@Import({PatrolResourceController.class, PatrolRecordController.class})
public class PatrolWebConfiguration {
}
