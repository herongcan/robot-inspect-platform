package com.robot.inspect.platform;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;
import static org.springframework.http.HttpStatus.*;

@Service
class AlarmHandling {
    enum Action {
        ACKNOWLEDGE("UNACKNOWLEDGED", "ACKNOWLEDGED", "acknowledged"),
        START_PROCESSING("ACKNOWLEDGED", "PROCESSING", "processing"),
        RESOLVE("PROCESSING", "RESOLVED", "resolved"),
        CLOSE("RESOLVED", "CLOSED", "closed");

        final String before;
        final String after;
        final String column;
        Action(String before, String after, String column) {
            this.before = before;
            this.after = after;
            this.column = column;
        }
    }

    private final JdbcTemplate jdbc;

    AlarmHandling(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void apply(String id, Action action, String actor, String trace, String description) {
        if (description != null && description.length() > 2048) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        var states = jdbc.queryForList("""
                SELECT condition_status,handling_status FROM alarm_record WHERE alarm_id=? FOR UPDATE
                """, id);
        if (states.isEmpty()) {
            throw new ResponseStatusException(NOT_FOUND);
        }
        var state = states.getFirst();
        if (!action.before.equals(state.get("handling_status"))
                || (action == Action.RESOLVE && !"RECOVERED".equals(state.get("condition_status")))) {
            throw new ResponseStatusException(CONFLICT);
        }
        String update = "UPDATE alarm_record SET handling_status=?, " + action.column
                + "_by=?, " + action.column + "_at=UTC_TIMESTAMP(3), version=version+1";
        if (action == Action.RESOLVE) {
            jdbc.update(update + ", resolution_description=? WHERE alarm_id=?", action.after, actor, description, id);
        } else {
            jdbc.update(update + " WHERE alarm_id=?", action.after, actor, id);
        }
        jdbc.update("""
                INSERT INTO sys_audit_log(operation_id,stage,attempt,actor_id,target_type,target_id,
                    action_code,outcome,reason_code,trace_id,occurred_at)
                VALUES(?,'RESULT',1,?,'ALARM',?,?,'SUCCESS','NONE',?,UTC_TIMESTAMP(3))
                """, UUID.randomUUID().toString(),actor,id,"ALARM_"+action.name(),trace);
    }
}
