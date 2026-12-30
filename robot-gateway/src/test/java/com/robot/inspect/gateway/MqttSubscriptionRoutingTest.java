package com.robot.inspect.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class MqttSubscriptionRoutingTest {
    private static final String A = "rb-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String B = "rb-bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

    @Test
    void keepsWildcardSubscriptionWhenRoutingIsAbsent() {
        var env = new MockEnvironment();
        assertArrayEquals(new String[]{"robot/+/heartbeat", "robot/+/telemetry"},
                MqttIngress.subscriptionTopics(env));
        env.withProperty("robot.command.enabled", "true");
        assertArrayEquals(new String[]{"robot/+/heartbeat", "robot/+/telemetry",
                "robot/+/command/ack", "robot/+/command/result"}, MqttIngress.subscriptionTopics(env));
        env.withProperty("robot.uplink.full", "true");
        assertEquals(6, MqttIngress.subscriptionTopics(env).length);
    }

    @Test
    void subscribesOnlyToOwnedDevicesWithAllSixFullUplinkTypes() {
        var env = new MockEnvironment().withProperty("ROBOT_MQTT_DEVICE_IDS", A + "," + B)
                .withProperty("robot.uplink.full", "true");
        var topics = Arrays.asList(MqttIngress.subscriptionTopics(env));
        assertEquals(12, topics.size());
        assertTrue(topics.contains("robot/" + A + "/command/result"));
        assertTrue(topics.contains("robot/" + B + "/heartbeat"));
        assertTrue(topics.stream().noneMatch(topic -> topic.contains("+") || topic.contains("#")));
    }

    @Test
    void rejectsInvalidOwnershipAndUnroutedDownlink() {
        for (String ids : new String[]{"", "+", A + "," + A}) {
            assertThrows(IllegalArgumentException.class,
                    () -> MqttIngress.subscriptionTopics(new MockEnvironment().withProperty("ROBOT_MQTT_DEVICE_IDS", ids)));
        }
        assertThrows(IllegalArgumentException.class, () -> MqttIngress.subscriptionTopics(
                new MockEnvironment().withProperty("ROBOT_MQTT_DEVICE_IDS", A)
                        .withProperty("robot.command.enabled", "true")));
    }
}
