package com.robot.inspect.user.application;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

@FunctionalInterface
public interface SecurityAudit {
    enum Stage { INTENT, RESULT, COMPENSATION, RECONCILIATION }
    enum Target { USER, DEVICE, API }
    enum Action {
        BOOTSTRAP_ADMIN, LOGIN, AUTHENTICATE, AUTHORIZE, CREATE_USER, EDIT_USER, ASSIGN_ROLE,
        ENABLE_USER, DISABLE_USER, REGISTER_DEVICE, EDIT_DEVICE, ENABLE_DEVICE, DISABLE_DEVICE,
        ROTATE_CREDENTIAL, REVOKE_CREDENTIAL
    }
    enum Outcome { PENDING, SUCCESS, DENIED, FAILED, UNKNOWN }
    enum Reason { NONE, BAD_CREDENTIALS, UNAUTHENTICATED, FORBIDDEN, CONFLICT, UNAVAILABLE, INTERNAL_ERROR }

    record Event(String operationId, Stage stage, int attempt, String actorId, Target targetType,
                 String targetId, Action action, Outcome outcome, Reason reason, String traceId, Instant occurredAt) {
        public Event {
            Objects.requireNonNull(stage);
            Objects.requireNonNull(targetType);
            Objects.requireNonNull(action);
            Objects.requireNonNull(outcome);
            Objects.requireNonNull(reason);
            if (attempt < 1 || !validId(operationId) || !validId(traceId)
                    || actorId != null && !validId(actorId) || targetId != null && !validId(targetId)) {
                throw new IllegalArgumentException("Invalid audit metadata");
            }
            occurredAt = occurredAt.truncatedTo(ChronoUnit.MILLIS);
        }

        private static boolean validId(String id) {
            return id != null && id.matches("[A-Za-z0-9_:-]{1,64}");
        }
    }

    void append(Event event);
}
