package com.robot.inspect.platform;

import com.robot.inspect.command.application.CommandOutcomes;
import com.robot.inspect.command.application.DeviceCommands;
import org.springframework.boot.SpringApplication;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.concurrent.Executors;

final class OutboxClaimScenario {
    public static void main(String[] args) throws Exception {
        try (var context = SpringApplication.run(PlatformApplication.class,
                "--server.address=127.0.0.1", "--server.port=0");
             var pool = Executors.newFixedThreadPool(2)) {
            var commands = context.getBean(DeviceCommands.class);
            var first = pool.submit(commands::claim);
            var second = pool.submit(commands::claim);
            var claims = java.util.stream.Stream.of(first.get(), second.get())
                    .flatMap(java.util.Optional::stream).toList();
            if (claims.size() != 1 || !args[1].equals(claims.getFirst().commandId())
                    || !"TIMEOUT".equals(commands.get(args[0]).commandStatus())
                    || commands.claim().isPresent()) {
                throw new AssertionError("Expired or multiply claimed command");
            }
            var jdbc = context.getBean(JdbcTemplate.class);
            var original = claims.getFirst();
            if (!commands.canPublish(original)) {
                throw new AssertionError("Active lease cannot publish");
            }
            jdbc.update("""
                    UPDATE device_command_outbox SET lease_until=UTC_TIMESTAMP(3) - INTERVAL 1 SECOND
                    WHERE command_id=?
                    """, original.commandId());
            var reclaimed = commands.claim().orElseThrow();
            if (!reclaimed.commandId().equals(original.commandId()) || commands.canPublish(original)
                    || !commands.canPublish(reclaimed) || reclaimed.retryCount() != 1) {
                throw new AssertionError("Expired lease was not fenced and reclaimed");
            }
            jdbc.update("UPDATE device_command_outbox SET expires_at=UTC_TIMESTAMP(3) WHERE command_id=?",
                    original.commandId());
            if (commands.canPublish(reclaimed) || commands.claim().isPresent()
                    || !"TIMEOUT".equals(commands.get(original.commandId()).commandStatus())) {
                throw new AssertionError("Command remained eligible after expiry");
            }
            var json = context.getBean(com.fasterxml.jackson.databind.ObjectMapper.class);
            var body = json.createObjectNode().put("commandType", "PING")
                    .put("expiresAt", java.time.Instant.now().plusSeconds(60).toString());
            body.putObject("payload");
            String user = jdbc.queryForObject("SELECT user_id FROM sys_user", String.class);
            String id = commands.create(original.deviceId(), user, "early-confirmation", body).commandId();
            var claim = commands.claim().orElseThrow();
            var outcomes = context.getBean(CommandOutcomes.class);
            outcomes.feedback(new com.robot.inspect.common.mq.CommandFeedback(id, "other-device", 0,
                    "ACK", java.util.Map.of()));
            outcomes.feedback(new com.robot.inspect.common.mq.CommandFeedback(id, original.deviceId(), 1,
                    "RESULT", java.util.Map.of("success", false)));
            Integer unrelated = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM device_command WHERE command_id=?
                    AND (device_ack_at IS NOT NULL OR execution_result IS NOT NULL)
                    """, Integer.class, id);
            if (unrelated == null || unrelated != 0) {
                throw new AssertionError("Feedback with mismatched device or credential applied to command");
            }
            outcomes.feedback(new com.robot.inspect.common.mq.CommandFeedback(id, original.deviceId(), 0,
                    "RESULT", java.util.Map.of("success", true)));
            outcomes.feedback(new com.robot.inspect.common.mq.CommandFeedback(id, original.deviceId(), 0,
                    "ACK", java.util.Map.of()));
            if (!"SENDING".equals(commands.get(id).commandStatus())) {
                throw new AssertionError("Application feedback impersonated broker confirmation");
            }
            outcomes.brokerAck(claim, 15);
            if (!"SUCCESS".equals(commands.get(id).commandStatus())) {
                throw new AssertionError("Buffered feedback did not reconcile after broker confirmation");
            }
        }
    }
}
