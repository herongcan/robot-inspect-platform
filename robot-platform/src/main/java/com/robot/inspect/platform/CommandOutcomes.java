package com.robot.inspect.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.mq.CommandFeedback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;

@Service
class CommandOutcomes {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;

    CommandOutcomes(JdbcTemplate jdbc, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    @Transactional
    public void brokerAck(DeviceCommands.Command claim, long ackSeconds) {
        var now = clock.instant();
        if (jdbc.update("""
                UPDATE device_command SET broker_ack_at=COALESCE(broker_ack_at,?),command_status='SENT'
                WHERE command_id=? AND version=? AND command_status='SENDING'
                """, Timestamp.from(now), claim.commandId(), claim.version()) == 0) {
            return;
        }
        jdbc.update("UPDATE device_command_outbox SET lease_until=? WHERE command_id=?",
                Timestamp.from(now.plusSeconds(ackSeconds + (1L << Math.min(10, claim.retryCount())))),
                claim.commandId());
        if ("PATROL".equals(claim.commandType())) {
            advance(claim.taskId(), "DISPATCHING", "DISPATCHED");
        }
        reconcile(claim.commandId());
    }

    @Transactional
    public void feedback(CommandFeedback event) {
        if (!"ACK".equals(event.type()) && !"RESULT".equals(event.type())) {
            return;
        }
        var matches = jdbc.queryForList("""
                SELECT command.command_id FROM device_command command
                JOIN robot_device device ON device.device_id=command.device_id
                JOIN device_command_outbox outbox ON outbox.command_id=command.command_id
                WHERE command.command_id=? AND command.device_id=? AND device.credential_version=?
                    AND device.enabled AND device.credential_status='ACTIVE'
                    AND (command.command_status='ACKED' OR outbox.expires_at>?)
                    AND command.command_status IN ('SENDING','SENT','ACKED') FOR UPDATE
                """, String.class, event.commandId(), event.deviceId(), event.credentialVersion(),
                Timestamp.from(clock.instant()));
        if (matches.isEmpty()) {
            return;
        }
        if ("ACK".equals(event.type())) {
            jdbc.update("UPDATE device_command SET device_ack_at=COALESCE(device_ack_at,?) WHERE command_id=?",
                    Timestamp.from(clock.instant()), event.commandId());
        } else {
            if (event.result() == null || !(event.result().get("success") instanceof Boolean)) {
                return;
            }
            jdbc.update("UPDATE device_command SET execution_result=COALESCE(execution_result,?) WHERE command_id=?",
                    json.valueToTree(event.result()).toString(), event.commandId());
        }
        reconcile(event.commandId());
    }

    private void reconcile(String id) {
        var row = jdbc.queryForMap("""
                SELECT task_id,command_type,broker_ack_at,device_ack_at,execution_result
                FROM device_command WHERE command_id=?
                """, id);
        if (row.get("broker_ack_at") == null || row.get("device_ack_at") == null) {
            return;
        }
        jdbc.update("UPDATE device_command SET command_status='ACKED' WHERE command_id=?", id);
        String task = "PATROL".equals(row.get("command_type")) ? (String) row.get("task_id") : null;
        if (task != null) {
            advance(task, "DISPATCHED", "ACCEPTED");
        }
        if (row.get("execution_result") == null) {
            return;
        }
        var result = parse(row.get("execution_result").toString());
        boolean success = result.path("success").asBoolean();
        if (task != null && success) {
            var points = jdbc.queryForList("SELECT point_id FROM patrol_task_point WHERE task_id=? ORDER BY sequence",
                    String.class, task);
            var actual = new java.util.ArrayList<String>();
            result.path("points").forEach(point -> actual.add(point.path("pointId").asText()));
            if (points.isEmpty() || !points.equals(actual)) {
                success = false;
            } else {
                advance(task, "ACCEPTED", "RUNNING");
                for (var point : result.path("points")) {
                    jdbc.update("""
                            UPDATE patrol_task_point SET execution_status='COMPLETED',result=?,
                                start_time=COALESCE(start_time,UTC_TIMESTAMP(3)),end_time=UTC_TIMESTAMP(3)
                            WHERE task_id=? AND point_id=?
                            """, point.toString(), task, point.path("pointId").asText());
                }
                advance(task, "RUNNING", "COMPLETED");
            }
        }
        if (task != null) {
            if (!success) {
                advance(task, "ACCEPTED", "FAILED");
            }
            jdbc.update("DELETE FROM robot_task_occupancy WHERE task_id=?", task);
        }
        jdbc.update("""
                UPDATE device_command SET command_status=?,execution_start_at=COALESCE(execution_start_at,device_ack_at),
                    completed_at=UTC_TIMESTAMP(3) WHERE command_id=?
                """,
                success ? "SUCCESS" : "FAILED", id);
    }

    private com.fasterxml.jackson.databind.JsonNode parse(String source) {
        try {
            return json.readTree(source);
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalStateException("Invalid result", failure);
        }
    }

    private void advance(String task, String from, String to) {
        if (task != null) {
            PatrolState.task(from, to);
            jdbc.update("""
                    UPDATE patrol_task SET task_status=?,version=version+1,
                        start_time=IF(?='RUNNING',UTC_TIMESTAMP(3),start_time),
                        end_time=IF(? IN ('COMPLETED','FAILED'),UTC_TIMESTAMP(3),end_time)
                    WHERE task_id=? AND task_status=?
                    """, to, to, to, task, from);
        }
    }
}
