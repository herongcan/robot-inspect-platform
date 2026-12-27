package com.robot.inspect.platform;

import com.robot.inspect.telemetry.application.TelemetryRepository;
import com.robot.inspect.telemetry.application.TelemetryService;
import com.robot.inspect.telemetry.storage.TelemetryStorageConfiguration;
import com.robot.inspect.telemetry.mysql.MySqlUplinkConfiguration;
import com.robot.inspect.telemetry.rest.TelemetryController;
import com.robot.inspect.uplink.api.NormalizedUplinkConsumer;
import com.robot.inspect.uplink.api.TelemetryDelivery;
import com.robot.inspect.uplink.api.UplinkConsumer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@Import({TelemetryStorageConfiguration.class, MySqlUplinkConfiguration.class, TelemetryController.class,
        TelemetryDelivery.class, NormalizedUplinkConsumer.class, UplinkConsumer.class})
class TelemetryModule {
    @Bean
    @ConditionalOnProperty(name = "robot.telemetry.enabled", havingValue = "true")
    TelemetryService telemetryService(TelemetryRepository repository) {
        return new TelemetryService(repository);
    }

}
