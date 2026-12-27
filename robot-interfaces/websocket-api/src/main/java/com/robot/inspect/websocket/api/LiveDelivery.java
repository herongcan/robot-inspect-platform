package com.robot.inspect.websocket.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.live.LiveEvent;
import com.robot.inspect.common.mq.Uplink;
import com.robot.inspect.device.DeviceStatus;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.transaction.event.TransactionalEventListener;

import java.io.IOException;
import java.util.Map;

final class LiveDelivery {
    private final ObjectMapper json;
    private final DeviceStatus devices;
    private final LiveWebSocket sockets;

    LiveDelivery(ObjectMapper json, DeviceStatus devices, LiveWebSocket sockets) {
        this.json = json;
        this.devices = devices;
        this.sockets = sockets;
    }

    @RabbitListener(queues = Uplink.LIVE)
    public void deliver(byte[] body) throws IOException {
        var message = json.readValue(body, Uplink.class);
        if (!"TELEMETRY".equals(message.messageType()) && !"HEARTBEAT".equals(message.messageType())
                && !"DEVICE_STATUS".equals(message.messageType())) {
            return;
        }
        var profile = devices.registration(message.deviceId());
        if (profile.isEmpty() || profile.orElseThrow().credentialVersion() != message.credentialVersion()) {
            return;
        }
        Map<String, Object> data = switch (message.messageType()) {
            case "TELEMETRY" -> message.payload();
            case "HEARTBEAT" -> Map.of("onlineStatus", "ONLINE");
            default -> message.payload().get("runningStatus") instanceof String status
                    ? Map.of("runningStatus", status) : Map.of();
        };
        sockets.push(new LiveEvent("TELEMETRY".equals(message.messageType()) ? "TELEMETRY" : "STATUS",
                message.deviceId(), message.timestamp(), data));
    }

    @TransactionalEventListener
    public void alarm(LiveEvent event) {
        try {
            sockets.push(event);
        } catch (IOException unavailable) {
            LoggerFactory.getLogger(LiveDelivery.class).warn("Live alarm serialization failed");
        }
    }
}
