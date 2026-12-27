package com.robot.inspect.device;

import com.robot.inspect.common.device.DeviceBroker;
import com.robot.inspect.common.device.DeviceBroker.Action;
import com.robot.inspect.common.device.DeviceBroker.Result;
import com.robot.inspect.user.application.SecurityAudit;
import com.robot.inspect.user.application.SecurityAudit.Outcome;
import com.robot.inspect.user.application.SecurityAudit.Reason;
import com.robot.inspect.user.application.SecurityAudit.Stage;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Supplier;

import static com.robot.inspect.device.DeviceModels.*;
import static com.robot.inspect.user.application.SecurityAudit.Action.*;

@Service
@EnableScheduling
public class DeviceService {
    private static final Log LOG = LogFactory.getLog(DeviceService.class);
    private static final int MAX_ATTEMPTS = 3;
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    private final SecureRandom random = new SecureRandom();
    private final DeviceStore store;
    private final DeviceBroker broker;
    private final SecurityAudit audit;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    public DeviceService(DeviceStore store, DeviceBroker broker, SecurityAudit audit,
                         PlatformTransactionManager transactions, Clock clock, ApplicationEventPublisher events) {
        this.store = store;
        this.broker = broker;
        this.audit = audit;
        this.clock = clock;
        this.events = events;
        this.tx = new TransactionTemplate(transactions);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public Listing list(String id, String type, String mapId, String onlineStatus, long offset, int limit) {
        if (id != null) {
            validateId(id);
        }
        optional(type, 32);
        optional(mapId, 64);
        optional(onlineStatus, 32);
        if (offset < 0 || limit < 1 || limit > 100) {
            throw new IllegalArgumentException();
        }
        return tx.execute(status -> store.list(id, type, mapId, onlineStatus, offset, limit));
    }

    public Profile detail(String id) {
        validateId(id);
        return list(id, null, null, null, 0, 1).records().stream().findFirst().orElseThrow(Missing::new);
    }

    public Profile edit(String id, Edit edit, Actor actor) {
        return local(id, actor, EDIT_DEVICE, () -> {
            store.lock(id).requireFree();
            store.edit(id, edit);
            return store.list(id, null, null, null, 0, 1).records().getFirst();
        });
    }

    public AccessView enable(String id, Actor actor) {
        return local(id, actor, ENABLE_DEVICE, () -> {
            Access access = store.lock(id);
            access.requireFree();
            if (!access.enabled()) {
                store.enable(id);
            }
            return new AccessView(id, true, access.credentialStatus(), access.credentialVersion());
        });
    }

    private <Value> Value local(String id, Actor actor, SecurityAudit.Action action, Supplier<Value> change) {
        validateId(id);
        String operationId = UUID.randomUUID().toString();
        return begin(operationId, id, actor, action, () -> {
            Value result = change.get();
            record(operationId, id, actor, action, Stage.RESULT, 1, Outcome.SUCCESS, Reason.NONE);
            return result;
        });
    }

    public Delivery register(Registration input, String key, Actor actor) {
        String id = "rb-" + UUID.randomUUID().toString().replace("-", "");
        return issue(reserve(id, Action.REGISTER, input, key, actor));
    }

    public Delivery rotate(String id, String key, Actor actor) {
        return issue(reserve(id, Action.ROTATE, null, key, actor));
    }

    public AccessView disable(String id, Actor actor) {
        return stop(id, Action.DISABLE, actor);
    }

    public AccessView revoke(String id, Actor actor) {
        return stop(id, Action.REVOKE, actor);
    }

    private AccessView stop(String id, Action action, Actor actor) {
        Operation op = reserve(id, action, null, null, actor);
        return execute(op, null);
    }

    private Delivery issue(Operation op) {
        char[] secret = new char[43];
        try {
            for (int index = 0; index < secret.length; index++) {
                secret[index] = ALPHABET.charAt(random.nextInt(ALPHABET.length()));
            }
            execute(op, secret);
            return new Delivery(op.deviceId(), new String(secret), op.expectedVersion() + 1);
        } finally {
            Arrays.fill(secret, '\0');
        }
    }

    private Operation reserve(String id, Action action, Registration registration, String key, Actor actor) {
        validateId(id);
        if (action == Action.REGISTER || action == Action.ROTATE) {
            required(key, 128);
        }
        String operationId = UUID.randomUUID().toString();
        return begin(operationId, id, actor, auditAction(action), () -> {
            if (action == Action.REGISTER) {
                store.insert(id, registration);
            }
            Access access = store.lock(id);
            access.requireFree();
            if (action == Action.ROTATE && !access.enabled()) {
                throw new Conflict();
            }
            var op = new Operation(operationId, id, action, actor, access.credentialVersion(), access.credentialStatus(), 0, false);
            store.reserve(op, key);
            if (action != Action.REGISTER) {
                events.publishEvent(new DeviceStatus.AccessChanging(id));
            }
            record(op, Stage.INTENT, Outcome.PENDING, Reason.NONE);
            return op;
        });
    }

    private <Value> Value begin(String operationId, String id, Actor actor, SecurityAudit.Action action,
                                Supplier<Value> work) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Device operations require an independent transaction boundary");
        }
        try {
            return tx.execute(status -> work.get());
        } catch (DuplicateKeyException | Conflict | Missing denied) {
            tx.executeWithoutResult(status -> record(operationId, id, actor, action, Stage.RESULT, 1,
                    Outcome.DENIED, Reason.CONFLICT));
            throw denied instanceof Missing ? new Missing() : new Conflict();
        }
    }

    private AccessView execute(Operation op, char[] secret) {
        Result result = apply(op, op.action(), secret);
        if (result == Result.SUCCESS || result == Result.NOT_APPLIED && op.issuesSecret()) {
            try {
                AccessView view = tx.execute(status -> {
                    if (result == Result.NOT_APPLIED) {
                        store.notApplied(op);
                        record(op, Stage.RESULT, Outcome.FAILED, Reason.UNAVAILABLE);
                        return null;
                    }
                    store.complete(op);
                    record(op, Stage.RESULT, Outcome.SUCCESS, Reason.NONE);
                    if (op.issuesSecret()) {
                        return null;
                    }
                    Access current = store.lock(op.deviceId());
                    return new AccessView(op.deviceId(), current.enabled(), current.credentialStatus(), current.credentialVersion());
                });
                if (result == Result.SUCCESS) {
                    return view;
                }
            } catch (RuntimeException failedCommit) {
                compensate(op, false);
            }
        } else {
            compensate(op, result == Result.UNKNOWN);
        }
        throw new IllegalStateException("Device operation not confirmed");
    }

    private Result apply(Operation op, Action action, char[] secret) {
        try {
            Result result = broker.apply(action, op.deviceId(), secret, op.operationId(), op.expectedVersion(), op.actor().traceId());
            return result == null ? Result.UNKNOWN : result;
        } catch (RuntimeException unavailable) {
            return Result.UNKNOWN;
        }
    }

    private void compensate(Operation op, boolean lateRisk) {
        LOG.warn("Device operation unconfirmed: " + op.operationId() + " device=" + op.deviceId());
        try {
            if (!tx.execute(status -> store.queueBlock(op, lateRisk))) {
                return;
            }
            try {
                tx.executeWithoutResult(status -> record(op, Stage.RESULT,
                        lateRisk ? Outcome.UNKNOWN : Outcome.FAILED, Reason.UNAVAILABLE));
            } catch (RuntimeException auditUnavailable) {
                LOG.error("Device failure audit unavailable: " + op.operationId());
            }
            recoverOne(op.operationId());
        } catch (RuntimeException unavailable) {
            LOG.error("Device recovery deferred: " + op.operationId());
        }
    }

    @Scheduled(fixedDelay = 10000)
    public void recover() {
        try {
            for (int index = 0; index < 10; index++) {
                if (!recoverOne(null)) {
                    break;
                }
            }
        } catch (RuntimeException unavailable) {
            LOG.error("Device recovery scan incomplete");
        }
    }

    private boolean recoverOne(String operationId) {
        Operation op = tx.execute(status -> store.claim(operationId));
        if (op == null) {
            return false;
        }
        Result result = op.attempt() > MAX_ATTEMPTS ? Result.UNKNOWN : apply(op, Action.BLOCK, null);
        boolean confirmed = result == Result.SUCCESS;
        boolean lateRisk = op.lateWriteRisk() || result == Result.UNKNOWN;
        boolean manual = confirmed ? lateRisk : op.attempt() >= MAX_ATTEMPTS;
        tx.executeWithoutResult(status -> {
            store.blockResult(op, confirmed, manual, lateRisk);
            boolean resolved = confirmed && !manual;
            record(op, Stage.COMPENSATION, resolved ? Outcome.SUCCESS : lateRisk ? Outcome.UNKNOWN : Outcome.FAILED,
                    resolved ? Reason.NONE : Reason.UNAVAILABLE);
        });
        if (manual) {
            LOG.error("Device quarantined; manual review required: " + op.operationId() + " device=" + op.deviceId());
        }
        return true;
    }

    private void record(Operation op, Stage stage, Outcome outcome, Reason reason) {
        record(op.operationId(), op.deviceId(), op.actor(), auditAction(op.action()), stage,
                Math.max(op.attempt(), 1), outcome, reason);
    }

    private void record(String operationId, String id, Actor actor, SecurityAudit.Action action, Stage stage,
                        int attempt, Outcome outcome, Reason reason) {
        audit.append(new SecurityAudit.Event(operationId, stage, attempt, actor.userId(), SecurityAudit.Target.DEVICE,
                id, action, outcome, reason, actor.traceId(), clock.instant()));
    }

    private static SecurityAudit.Action auditAction(Action action) {
        return switch (action) {
            case REGISTER -> REGISTER_DEVICE;
            case ROTATE -> ROTATE_CREDENTIAL;
            case REVOKE -> REVOKE_CREDENTIAL;
            case DISABLE -> DISABLE_DEVICE;
            case BLOCK -> throw new IllegalArgumentException();
        };
    }

    private static void validateId(String id) {
        if (id == null || !id.matches("rb-[0-9a-f]{32}")) {
            throw new IllegalArgumentException("Invalid device ID");
        }
    }
}
