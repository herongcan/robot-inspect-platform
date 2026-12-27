package com.robot.inspect.telemetry.storage;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@Import(TelemetryStore.class)
public class TelemetryStorageConfiguration {}
