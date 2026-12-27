package com.robot.inspect.patrol.application;

import java.util.List;
import java.util.Optional;

public interface TaskDispatch {
    Optional<PatrolTasks.Task> assign(String id, Integer expectedVersion);

    List<String> pending();
}
