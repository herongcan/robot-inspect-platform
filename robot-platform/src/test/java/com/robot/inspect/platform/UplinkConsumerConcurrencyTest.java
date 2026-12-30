package com.robot.inspect.platform;

import com.robot.inspect.common.mq.Uplink;
import com.robot.inspect.uplink.api.UplinkConsumer;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.annotation.RabbitListener;

import static org.junit.jupiter.api.Assertions.*;

class UplinkConsumerConcurrencyTest {
    @Test
    void telemetryBatchConcurrencyIsOptIn() throws Exception {
        var listener = com.robot.inspect.uplink.api.TelemetryDelivery.class
                .getDeclaredMethod("consume", java.util.List.class).getAnnotation(RabbitListener.class);
        assertNotNull(listener);
        assertEquals("telemetryBatchFactory", listener.containerFactory());
        assertEquals("${robot.uplink.telemetry.concurrency:1}", listener.concurrency());
    }

    @Test
    void statusConsumptionUsesBoundedConfigurableConcurrency() throws Exception {
        var listener = UplinkConsumer.class.getDeclaredMethod("consume", byte[].class)
                .getAnnotation(RabbitListener.class);
        assertNotNull(listener);
        assertArrayEquals(new String[]{Uplink.STATUS}, listener.queues());
        assertTrue(listener.concurrency().startsWith("${robot.uplink.status.concurrency:"),
                "Status listener must declare bounded configurable concurrency");
        assertTrue(listener.concurrency().endsWith("}"));
        int defaultConcurrency = Integer.parseInt(listener.concurrency()
                .substring(listener.concurrency().indexOf(':') + 1, listener.concurrency().length() - 1));
        assertTrue(defaultConcurrency >= 2 && defaultConcurrency <= 16,
                "Status concurrency must be bounded and parallel");
    }

    @Test
    void normalizedConsumptionUsesBoundedConfigurableConcurrency() throws Exception {
        var listener = com.robot.inspect.uplink.api.NormalizedUplinkConsumer.class
                .getDeclaredMethod("consume", byte[].class).getAnnotation(RabbitListener.class);
        assertNotNull(listener);
        assertArrayEquals(new String[]{Uplink.NORMALIZED}, listener.queues());
        assertTrue(listener.concurrency().startsWith("${robot.uplink.normalized.concurrency:"),
                "Normalized listener must declare bounded configurable concurrency");
        int defaultConcurrency = Integer.parseInt(listener.concurrency()
                .substring(listener.concurrency().indexOf(':') + 1, listener.concurrency().length() - 1));
        assertTrue(defaultConcurrency >= 2 && defaultConcurrency <= 16,
                "Normalized concurrency must be bounded and parallel");
    }

    @Test
    void alarmConsumptionUsesBoundedConfigurableConcurrency() throws Exception {
        var listener = com.robot.inspect.uplink.api.AlarmDelivery.class
                .getDeclaredMethod("consume", byte[].class).getAnnotation(RabbitListener.class);
        assertNotNull(listener);
        assertArrayEquals(new String[]{Uplink.ALARM}, listener.queues());
        assertTrue(listener.concurrency().startsWith("${robot.uplink.alarm.concurrency:"),
                "Alarm listener must declare bounded configurable concurrency");
        int defaultConcurrency = Integer.parseInt(listener.concurrency()
                .substring(listener.concurrency().indexOf(':') + 1, listener.concurrency().length() - 1));
        assertTrue(defaultConcurrency >= 2 && defaultConcurrency <= 16,
                "Alarm concurrency must be bounded and parallel");
    }

    @Test
    void profileLookupUsesBoundedConfigurableConcurrency() throws Exception {
        var listener = UplinkConsumer.class.getDeclaredMethod("lookup", String.class)
                .getAnnotation(RabbitListener.class);
        assertNotNull(listener);
        assertArrayEquals(new String[]{Uplink.PROFILE}, listener.queues());
        assertTrue(listener.concurrency().startsWith("${robot.uplink.profile.concurrency:"),
                "Profile lookup must declare bounded configurable concurrency");
        int defaultConcurrency = Integer.parseInt(listener.concurrency()
                .substring(listener.concurrency().indexOf(':') + 1, listener.concurrency().length() - 1));
        assertTrue(defaultConcurrency >= 2 && defaultConcurrency <= 16,
                "Profile lookup concurrency must be bounded and parallel");
    }

    @Test
    void databasePoolCoversBoundedConsumers() throws Exception {
        var properties = new java.util.Properties();
        try (var input = java.nio.file.Files.newInputStream(
                java.nio.file.Path.of("src/main/resources/application.properties"))) {
            properties.load(input);
        }
        String setting = properties.getProperty("spring.datasource.hikari.maximum-pool-size");
        assertNotNull(setting, "Hikari pool size must be configured for bounded parallel consumers");
        int configured = Integer.parseInt(setting.substring(setting.lastIndexOf(':') + 1, setting.length() - 1));
        assertTrue(configured >= 48, "Hikari pool must cover parallel consumers plus HTTP and lookup headroom");
    }
}
