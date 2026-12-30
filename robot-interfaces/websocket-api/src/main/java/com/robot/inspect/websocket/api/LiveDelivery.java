package com.robot.inspect.websocket.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.live.LiveEvent;
import com.robot.inspect.common.mq.Uplink;
import com.robot.inspect.common.mq.LiveQueues;
import com.robot.inspect.device.DeviceStatus;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.transaction.event.TransactionalEventListener;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.Map;

final class LiveDelivery {
    private static final int RECENT_MESSAGES_LIMIT = 65_536;

    private record MessageKey(String deviceId, int credentialVersion, String messageId) {}

    private final ObjectMapper json;
    private final DeviceStatus devices;
    private final LiveWebSocket sockets;
    private final LinkedHashSet<MessageKey> recentMessages = new LinkedHashSet<>();

    LiveDelivery(ObjectMapper json, DeviceStatus devices, LiveWebSocket sockets) {
        this.json = json;
        this.devices = devices;
        this.sockets = sockets;
    }

    @RabbitListener(queues = Uplink.LIVE, autoStartup = "#{!${robot.websocket.partitioned:false}}")
    public void deliver(byte[] body) throws IOException {
        deliver(body, false);
    }

    private void deliver(byte[] body, boolean suppressReplay) throws IOException {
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
        var event = new LiveEvent("TELEMETRY".equals(message.messageType()) ? "TELEMETRY" : "STATUS",
                message.deviceId(), message.timestamp(), data);
        if (!suppressReplay) {
            sockets.push(event);
            return;
        }
        var key = new MessageKey(message.deviceId(), message.credentialVersion(), message.messageId());
        synchronized (recentMessages) {
            if (recentMessages.contains(key)) return;
        }
        // Each device has a single serial consumer. Record only after a successful push.
        sockets.push(event);
        synchronized (recentMessages) {
            recentMessages.add(key);
            if (recentMessages.size() > RECENT_MESSAGES_LIMIT) recentMessages.removeFirst();
        }
    }

    @RabbitListener(queues = LiveQueues.FIRST, concurrency = "1", autoStartup = "${robot.websocket.partitioned:false}")
    @RabbitListener(queues = LiveQueues.SECOND, concurrency = "1", autoStartup = "${robot.websocket.partitioned:false}")
    @RabbitListener(queues = LiveQueues.THIRD, concurrency = "1", autoStartup = "${robot.websocket.partitioned:false}")
    @RabbitListener(queues = LiveQueues.FOURTH, concurrency = "1", autoStartup = "${robot.websocket.partitioned:false}")
    public void deliverPartitioned(byte[] body) throws IOException {
        deliver(body, true);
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
