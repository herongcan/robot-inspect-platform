package com.robot.inspect.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DeviceAdapterRegistryTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(DeviceAdapterRegistry.class, SimulatorDeviceAdapter.class);

    @Test
    void injectsBothAdaptersByProtocolNotBeanNameOrOrder() {
        context.withUserConfiguration(MqttDeviceAdapter.class).run(application -> {
            assertThat(application).hasNotFailed().hasSingleBean(DeviceAdapterRegistry.class);
            var registry = application.getBean(DeviceAdapterRegistry.class);
            assertThat(registry.require("MQTT_VENDOR_B")).isInstanceOf(SimulatorDeviceAdapter.class);
            assertThat(registry.require("MQTT_VENDOR_A")).isInstanceOf(MqttDeviceAdapter.class);
        });
    }

    @Test
    void missingAdapterStopsSpringStartup() {
        context.run(application -> assertThat(application.getStartupFailure())
                .hasRootCauseInstanceOf(IllegalStateException.class)
                .hasRootCauseMessage("Missing device adapter"));
    }

    @Test
    void duplicateBusinessKeyStopsSpringStartup() {
        context.withUserConfiguration(MqttDeviceAdapter.class)
                .withBean("otherName", DeviceAdapter.class, MqttDeviceAdapter::new)
                .run(application -> assertThat(application.getStartupFailure())
                        .hasRootCauseInstanceOf(IllegalStateException.class)
                        .hasRootCauseMessage("Duplicate device adapter"));
    }

    @Test
    void unknownAdapterCannotWidenAllowedProtocols() {
        var unknown = new DeviceAdapter() {
            @Override
            public String getProtocolType() {
                return "private-input";
            }

            @Override
            public Fields fields() {
                throw new AssertionError("Unregistered adapter must not be used");
            }
        };
        assertThatThrownBy(() -> new DeviceAdapterRegistry(List.of(new MqttDeviceAdapter(),
                new SimulatorDeviceAdapter(), unknown)))
                .isInstanceOf(IllegalStateException.class).hasMessageNotContaining("private-input");
    }
}
