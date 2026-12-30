package com.robot.inspect.platform;

import com.robot.inspect.common.mq.LiveQueues;
import com.robot.inspect.common.mq.Uplink;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.annotation.RabbitListener;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class LiveQueueRoutingTest {
    @Test
    void keepsDefaultAndUsesOneDeterministicQueuePerDevice() {
        assertEquals(Uplink.LIVE, LiveQueues.destination(false, "rb-a"));
        var destination = LiveQueues.destination(true, "rb-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        assertEquals(destination, LiveQueues.destination(true, "rb-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"));
        assertEquals(4, Set.copyOf(LiveQueues.PARTITIONS).size());
        assertTrue(LiveQueues.PARTITIONS.contains(destination));
    }

    @Test
    void eachShardHasItsOwnSerialListener() throws Exception {
        var delivery = Class.forName("com.robot.inspect.websocket.api.LiveDelivery");
        var listeners = delivery.getDeclaredMethod("deliverPartitioned", byte[].class)
                .getAnnotationsByType(RabbitListener.class);
        assertEquals(4, listeners.length);
        assertEquals(Set.copyOf(LiveQueues.PARTITIONS), Arrays.stream(listeners)
                .map(listener -> listener.queues()[0]).collect(Collectors.toSet()));
        assertTrue(Arrays.stream(listeners).allMatch(listener ->
                listener.queues().length == 1 && "1".equals(listener.concurrency())));
    }
}
