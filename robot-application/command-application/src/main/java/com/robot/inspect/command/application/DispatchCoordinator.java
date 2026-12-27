package com.robot.inspect.command.application;

public interface DispatchCoordinator {
    boolean lock(String taskId);

    void unlock(String taskId);
}
