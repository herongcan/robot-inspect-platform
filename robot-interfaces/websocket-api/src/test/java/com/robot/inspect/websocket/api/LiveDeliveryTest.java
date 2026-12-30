package com.robot.inspect.websocket.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.live.LiveEvent;
import com.robot.inspect.common.mq.Uplink;
import com.robot.inspect.device.DeviceStatus;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class LiveDeliveryTest {
    private static final String DEVICE = "rb-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private final ObjectMapper json = new ObjectMapper();
    private final DeviceStatus devices = mock(DeviceStatus.class);
    private final LiveWebSocket sockets = mock(LiveWebSocket.class);
    private final LiveDelivery delivery = new LiveDelivery(json, devices, sockets);

    @Test
    void partitionedDeliverySuppressesRedeliveryButAcceptsNewMessagesAndCredentialVersions() throws Exception {
        when(devices.registration(DEVICE)).thenReturn(Optional.of(new DeviceStatus.Registration("MQTT_VENDOR_A", 1)));
        delivery.deliverPartitioned(frame("original", 1));
        delivery.deliverPartitioned(frame("original", 1));
        verify(sockets, times(1)).push(any(LiveEvent.class));
        delivery.deliverPartitioned(frame("new", 1));
        when(devices.registration(DEVICE)).thenReturn(Optional.of(new DeviceStatus.Registration("MQTT_VENDOR_A", 2)));
        delivery.deliverPartitioned(frame("original", 2));
        verify(sockets, times(3)).push(any(LiveEvent.class));
    }

    @Test
    void failedPushDoesNotSuppressRetry() throws Exception {
        when(devices.registration(DEVICE)).thenReturn(Optional.of(new DeviceStatus.Registration("MQTT_VENDOR_A", 1)));
        doThrow(new IOException()).doNothing().when(sockets).push(any(LiveEvent.class));
        assertThrows(IOException.class, () -> delivery.deliverPartitioned(frame("retry", 1)));
        delivery.deliverPartitioned(frame("retry", 1));
        delivery.deliverPartitioned(frame("retry", 1));
        verify(sockets, times(2)).push(any(LiveEvent.class));
    }

    private byte[] frame(String messageId, int generation) throws IOException {
        return json.writeValueAsBytes(new Uplink(messageId, DEVICE, "TELEMETRY", 1000, 1, "trace",
                "1.0", Map.of("batteryLevel", 80), "MQTT_VENDOR_A", generation, 1000));
    }
}
