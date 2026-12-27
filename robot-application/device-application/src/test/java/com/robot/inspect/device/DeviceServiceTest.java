package com.robot.inspect.device;

import com.robot.inspect.common.device.DeviceBroker;
import com.robot.inspect.user.application.SecurityAudit;
import org.springframework.context.ApplicationEventPublisher;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static com.robot.inspect.common.device.DeviceBroker.Action.*;
import static com.robot.inspect.common.device.DeviceBroker.Result.*;
import static com.robot.inspect.device.DeviceModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeviceServiceTest {
    private final DeviceStore store = mock(DeviceStore.class);
    private final SecurityAudit audit = mock(SecurityAudit.class);
    private final DeviceBroker broker = mock(DeviceBroker.class);
    private final PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final Actor actor = new Actor("user-1", "trace-1");
    private final String id = "rb-" + "a".repeat(32);
    private final DeviceService service = new DeviceService(store, broker, audit, tx, Clock.systemUTC(), events);

    DeviceServiceTest() {
        when(tx.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        when(store.lock(id)).thenReturn(new Access(id, true, "ACTIVE", 3, 7, null));
        when(store.queueBlock(any(), anyBoolean())).thenReturn(true);
    }

    @Test
    void onlySuccessfulRotationDeliversOnceAndClearsBrokerBuffer() {
        var buffer = new AtomicReference<char[]>();
        when(broker.apply(eq(ROTATE), eq(id), any(), anyString(), eq(3), eq(actor.traceId())))
                .thenAnswer(call -> { buffer.set(call.getArgument(2)); return SUCCESS; });
        var result = service.rotate(id, "key-1", actor);
        var order = inOrder(tx, store, broker, audit);
        order.verify(store).reserve(any(), eq("key-1"));
        order.verify(audit).append(argThat(event -> event.stage() == SecurityAudit.Stage.INTENT));
        order.verify(tx).commit(any());
        order.verify(broker).apply(eq(ROTATE), eq(id), any(), anyString(), eq(3), eq(actor.traceId()));
        order.verify(store).complete(any());
        order.verify(audit).append(argThat(event -> event.outcome() == SecurityAudit.Outcome.SUCCESS));
        order.verify(tx).commit(any());
        assertEquals(4, result.credentialVersion());
        assertTrue(result.deviceSecret().length() >= 32);
        assertFalse(result.toString().contains(result.deviceSecret()));
        assertArrayEquals(new char[buffer.get().length], buffer.get());
    }

    @Test
    void accessChangingEventIsPublishedAfterCredentialChangingReservation() {
        when(broker.apply(eq(ROTATE), eq(id), any(), anyString(), eq(3), eq(actor.traceId())))
                .thenReturn(SUCCESS);
        service.rotate(id, "key-event", actor);
        verify(events).publishEvent(new DeviceStatus.AccessChanging(id));
    }

    @Test
    void rejectsPendingDisabledAndMissingIdempotencyBeforeCallingBroker() {
        assertThrows(IllegalArgumentException.class, () -> service.rotate(id, " ", actor));
        when(store.lock(id)).thenReturn(new Access(id, false, "REVOKED", 3, 7, null),
                new Access(id, true, "PENDING", 3, 7, "other"));
        assertThrows(Conflict.class, () -> service.rotate(id, "key-1", actor));
        assertThrows(Conflict.class, () -> service.rotate(id, "key-2", actor));
        verifyNoInteractions(broker);
    }

    @Test
    void unknownRotationIsIsolatedAndNeverReportedSuccessful() {
        when(broker.apply(eq(ROTATE), eq(id), any(), anyString(), eq(3), anyString())).thenReturn(UNKNOWN);
        assertThrows(IllegalStateException.class, () -> service.rotate(id, "key-3", actor));
        verify(store).queueBlock(any(), eq(true));
        verify(store, never()).complete(any());
        verify(audit).append(argThat(event -> event.outcome() == SecurityAudit.Outcome.UNKNOWN));
    }

    @Test
    void registrationValidatesProtocolAndUniqueCapabilitiesBeforeWriting() {
        var field = new Capability("camera", "rgb");
        assertThrows(IllegalArgumentException.class, () -> new Registration("robot", "type", "maker", "model",
                "other", "1.0", null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Registration("robot", "type", "maker", "model",
                "MQTT_VENDOR_A", "1.0", null, List.of(field, field)));
        verifyNoInteractions(broker);
    }

    @Test
    void failedTerminalAuditForcesBlockWithoutDeliveringSecret() {
        when(broker.apply(eq(ROTATE), eq(id), any(), anyString(), eq(3), anyString())).thenReturn(SUCCESS);
        doThrow(new IllegalStateException()).when(audit).append(argThat(event -> event.outcome() == SecurityAudit.Outcome.SUCCESS));
        assertThrows(IllegalStateException.class, () -> service.rotate(id, "key-4", actor));
        verify(tx).rollback(any());
        verify(store).queueBlock(any(), eq(false));
    }

    @Test
    void restartAfterRemoteSuccessFencesLateRotation() {
        var op = new Operation("op-1", id, ROTATE, actor, 3, "ACTIVE", 1, true);
        when(store.claim(null)).thenReturn(op).thenReturn(null);
        when(broker.apply(BLOCK, id, null, "op-1", 3, actor.traceId())).thenReturn(SUCCESS);
        service.recover();
        verify(store).blockResult(op, true, true, true);
        verify(audit).append(argThat(event -> event.stage() == SecurityAudit.Stage.COMPENSATION
                && event.outcome() == SecurityAudit.Outcome.UNKNOWN));
    }

    @Test
    void disableMustTerminateActivePublisher() {
        when(broker.apply(eq(DISABLE), eq(id), isNull(), anyString(), eq(3), anyString())).thenReturn(NOT_APPLIED);
        assertThrows(IllegalStateException.class, () -> service.disable(id, actor));
        verify(store).queueBlock(any(), eq(false));
        verify(store, never()).complete(any());
    }

    @Test
    void enableDoesNotRecreateCredentials() {
        when(store.lock(id)).thenReturn(new Access(id, false, "REVOKED", 3, 8, null));
        assertEquals(new AccessView(id, true, "REVOKED", 3), service.enable(id, actor));
        verify(store).enable(id);
        verifyNoInteractions(broker);
    }

    @Test
    void permanentAuditOutageAfterGrantDoesNotDelayBlock() {
        when(broker.apply(eq(ROTATE), eq(id), any(), anyString(), eq(3), anyString())).thenReturn(SUCCESS);
        doThrow(new IllegalStateException()).when(audit).append(argThat(event -> event.stage() != SecurityAudit.Stage.INTENT));
        when(store.claim(anyString())).thenAnswer(call ->
                new Operation(call.getArgument(0), id, ROTATE, actor, 3, "ACTIVE", 1, false));
        assertThrows(IllegalStateException.class, () -> service.rotate(id, "key-5", actor));
        verify(broker).apply(eq(BLOCK), eq(id), isNull(), anyString(), eq(3), eq(actor.traceId()));
    }

    @Test
    void duplicateKeyRollsBackBeforeBroker() {
        doThrow(new org.springframework.dao.DuplicateKeyException("repeat")).when(store).reserve(any(), eq("repeat"));
        assertThrows(Conflict.class, () -> service.rotate(id, "repeat", actor));
        verify(tx).rollback(any());
        verify(audit).append(argThat(event -> event.outcome() == SecurityAudit.Outcome.DENIED));
        verifyNoInteractions(broker);
    }

    @Test
    void definiteGrantFailureDoesNotBlockExistingCredential() {
        when(broker.apply(eq(ROTATE), eq(id), any(), anyString(), eq(3), anyString())).thenReturn(NOT_APPLIED);
        assertThrows(IllegalStateException.class, () -> service.rotate(id, "key-6", actor));
        verify(store).notApplied(argThat(op -> op.priorStatus().equals("ACTIVE")));
        verify(store, never()).queueBlock(any(), anyBoolean());
    }

    @Test
    void compensationStopsAfterThirdFailure() {
        Operation op = new Operation("op-2", id, DISABLE, actor, 3, "ACTIVE", 3, false);
        when(store.claim(null)).thenReturn(op).thenReturn(null);
        when(broker.apply(BLOCK, id, null, "op-2", 3, actor.traceId())).thenReturn(NOT_APPLIED);
        service.recover();
        verify(store).blockResult(op, false, true, false);
    }

    @Test
    void registrationRequiresManufacturerAndModel() {
        assertThrows(IllegalArgumentException.class, () -> new Registration("name", "type", null, "m",
                "MQTT_VENDOR_B", "1.0", null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Registration("name", "type", "maker", null,
                "MQTT_VENDOR_B", "1.0", null, List.of()));
    }
}
