package com.robot.inspect.platform;

import com.robot.inspect.command.application.DispatchCoordinator;
import com.robot.inspect.patrol.application.TaskDispatch;
import com.robot.inspect.uplink.api.DispatchTicker;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.Mockito.*;

class DispatchTickerTest {
    @Test
    void releasesLockAfterAssignment() {
        var dispatch = mock(TaskDispatch.class);
        var coordinator = mock(DispatchCoordinator.class);
        when(dispatch.pending()).thenReturn(List.of("task-1"));
        when(coordinator.lock("task-1")).thenReturn(true);
        var ticker = new DispatchTicker(dispatch, coordinator);
        ticker.assign();
        verify(coordinator).lock("task-1");
        verify(dispatch).assign("task-1", null);
        verify(coordinator).unlock("task-1");
    }

    @Test
    void doesNotDispatchWhenAnotherWorkerOwnsLock() {
        var dispatch = mock(TaskDispatch.class);
        var coordinator = mock(DispatchCoordinator.class);
        when(dispatch.pending()).thenReturn(List.of("task-1"));
        when(coordinator.lock("task-1")).thenReturn(false);
        new DispatchTicker(dispatch, coordinator).assign();
        verify(dispatch, never()).assign("task-1", null);
        verify(coordinator, never()).unlock("task-1");
    }
}
