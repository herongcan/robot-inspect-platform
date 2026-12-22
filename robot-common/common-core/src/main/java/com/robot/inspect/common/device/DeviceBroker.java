package com.robot.inspect.common.device;

/** One synchronous broker attempt outside database transactions. The caller owns and clears the secret. */
public interface DeviceBroker {
    enum Action { REGISTER, ROTATE, REVOKE, DISABLE, BLOCK }
    enum Result { SUCCESS, NOT_APPLIED, UNKNOWN }

    /** NOT_APPLIED requires proof that no remote change was made. Never retain secret material. */
    Result apply(Action action, String deviceId, char[] secret, String operationId,
                 int expectedVersion, String traceId);
}
