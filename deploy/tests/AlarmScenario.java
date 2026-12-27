package com.robot.inspect.platform;

import com.robot.inspect.alarm.application.AlarmEngine;
import com.robot.inspect.common.mq.Uplink;
import org.springframework.boot.SpringApplication;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;

final class AlarmScenario {
    private static final String DEVICE = "rb-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final long START = System.currentTimeMillis()-10000;

    public static void main(String[] args) throws Exception {
        var settings = new String[]{"--server.address=127.0.0.1","--server.port=0","--robot.alarm.enabled=true"};
        try(var context = SpringApplication.run(PlatformApplication.class, settings)) {
            var jdbc = context.getBean(JdbcTemplate.class);
            jdbc.update("""
                    INSERT INTO robot_device(device_id,device_name,device_type,protocol_type,protocol_version,
                    running_status,online_status,credential_status,credential_version)
                    VALUES(?,'fixture','WHEEL','MQTT_VENDOR_A','1.0','IDLE','ONLINE','ACTIVE',1)
                    """,DEVICE);
            jdbc.update("""
                    INSERT INTO alarm_rule(rule_id,rule_name,metric,operator,threshold,recovery_threshold,
                    duration_seconds,alarm_level,enabled) VALUES('rule','fixture','temperature','GTE',50,45,3,'WARN',TRUE)
                    """);
            var engine = context.getBean(AlarmEngine.class);
            engine.accept(sample(1,0,50));
            engine.accept(sample(2,2999,51));
            count(jdbc,0,0);
        }
        try(var context = SpringApplication.run(PlatformApplication.class, settings);
            var pool = java.util.concurrent.Executors.newFixedThreadPool(4)) {
            var jdbc = context.getBean(JdbcTemplate.class);
            var engine = context.getBean(AlarmEngine.class);
            var jobs = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for(int index=0;index<4;index++) jobs.add(pool.submit(() -> engine.accept(sample(3,3000,51))));
            for(var job:jobs) job.get();
            count(jdbc,1,0);
            jdbc.update("UPDATE alarm_record SET handling_status='PROCESSING'");
            engine.accept(sample(2,2999,0));
            engine.accept(sample(4,3500,48));
            count(jdbc,1,0);
            engine.accept(sample(5,4000,44));
            count(jdbc,0,1);
            if (!"PROCESSING".equals(jdbc.queryForObject("SELECT handling_status FROM alarm_record",String.class))) {
                throw new AssertionError("System recovery overwrote handling state");
            }
            engine.accept(sample(6,4500,50));
            var rabbit = context.getBean(org.springframework.amqp.rabbit.core.RabbitTemplate.class);
            var json = context.getBean(com.fasterxml.jackson.databind.ObjectMapper.class);
            rabbit.convertAndSend("robot.alarm.evaluate",json.writeValueAsBytes(sample(7,7500,51)));
            long deadline = System.nanoTime()+java.time.Duration.ofSeconds(10).toNanos();
            while (jdbc.queryForObject("SELECT COUNT(*) FROM alarm_record",Integer.class) < 2
                    && System.nanoTime() < deadline) Thread.sleep(100);
            count(jdbc,1,1);
        }
    }

    private static Uplink sample(long sequence,long offset,int value) {
        return new Uplink("alarm-"+sequence,DEVICE,"TELEMETRY",START+offset,sequence,"trace","1.0",
                Map.of("metric","temperature","value",value,"unit","C"),"MQTT_VENDOR_A",1,START+offset);
    }

    private static void count(JdbcTemplate jdbc,int active,int recovered) {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM alarm_record WHERE condition_status='ACTIVE'",Integer.class)!=active
                || jdbc.queryForObject("SELECT COUNT(*) FROM alarm_record WHERE condition_status='RECOVERED'",Integer.class)!=recovered) {
            throw new AssertionError("Incorrect condition state counts");
        }
    }
}
