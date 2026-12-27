package com.robot.inspect.telemetry.application;

public interface UplinkReceiptRepository {
    void record(String deviceId, String messageId, String messageType);
}
