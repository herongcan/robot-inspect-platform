package com.robot.inspect.telemetry.mysql;

import com.robot.inspect.telemetry.application.UplinkReceiptRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

public class MySqlUplinkReceiptRepository implements UplinkReceiptRepository {
    private final JdbcTemplate jdbc;

    public MySqlUplinkReceiptRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void record(String deviceId, String messageId, String messageType) {
        try {
            jdbc.update("""
                    INSERT INTO normalized_uplink_receipt(device_id,message_id,message_type) VALUES(?,?,?)
                    """, deviceId,messageId,messageType);
        } catch (DuplicateKeyException alreadyRecorded) {
            return;
        }
    }
}
