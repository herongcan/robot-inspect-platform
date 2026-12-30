package com.robot.inspect.platform;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

final class WebSocketScenario {
    private static final String A="rb-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String B="rb-bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final HttpClient HTTP=HttpClient.newHttpClient();

    public static void main(String[] args) throws Exception {
        try (var context = (ServletWebServerApplicationContext) SpringApplication.run(PlatformApplication.class,
                "--server.address=127.0.0.1","--server.port=0","--robot.websocket.enabled=true",
                "--robot.alarm.enabled=true","--robot.websocket.buffer=8")) {
            var jdbc = context.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
            String id = jdbc.queryForObject("SELECT user_id FROM sys_user",String.class);
            var tokens=context.getBean(com.robot.inspect.common.security.JwtAccessTokens.class);
            long version=jdbc.queryForObject("SELECT security_version FROM sys_user",Long.class);
            String token=tokens.issue(id,version);
            int port=context.getWebServer().getPort();
            String uri="ws://127.0.0.1:"+port+"/api/v1/ws";
            jdbc.update("""
                    INSERT INTO sys_user(user_id,username,password_hash,status)
                    SELECT 'ws-viewer','ws-viewer',password_hash,'ENABLED' FROM sys_user WHERE user_id=?
                    """,id);
            jdbc.update("""
                    INSERT INTO sys_user_role(user_id,role_id)
                    SELECT 'ws-viewer',id FROM sys_role WHERE role_code='VIEWER'
                    """);
            String viewer=tokens.issue("ws-viewer",0);
            rejects(uri,null,401);
            rejects(uri,"invalid",401);
            rejects(uri+"?deviceId=wrong",token,400);
            var listener=new Listener();
            var socket=connect(uri+"?deviceId="+A,viewer,listener);
            for (String device : java.util.List.of(A,B)) jdbc.update("""
                    INSERT INTO robot_device(device_id,device_name,device_type,protocol_type,protocol_version,
                    running_status,online_status,credential_status,credential_version)
                    VALUES(?,'fixture','WHEEL','MQTT_VENDOR_A','1.0','IDLE','ONLINE','ACTIVE',1)
                    """,device);
            var rabbit=context.getBean(org.springframework.amqp.rabbit.core.RabbitTemplate.class);
            var json=context.getBean(com.fasterxml.jackson.databind.ObjectMapper.class);
            var live=context.getBean(com.robot.inspect.websocket.api.LiveWebSocket.class);
            publish(rabbit,json,com.robot.inspect.common.mq.Uplink.LIVE,B,"HEARTBEAT",Map.of());
            publish(rabbit,json,com.robot.inspect.common.mq.Uplink.LIVE,A,"HEARTBEAT",Map.of());
            assertEvent(listener,"STATUS",A);
            publish(rabbit,json,com.robot.inspect.common.mq.Uplink.LIVE,A,"TELEMETRY",Map.of("batteryLevel",80));
            assertEvent(listener,"TELEMETRY",A);
            for (int battery : List.of(81, 82, 83)) {
                publish(rabbit,json,com.robot.inspect.common.mq.Uplink.LIVE,A,"TELEMETRY",Map.of("batteryLevel",battery));
            }
            for (int battery : List.of(81, 82, 83)) {
                String frame = assertEvent(listener,"TELEMETRY",A);
                if (json.readTree(frame).path("data").path("batteryLevel").asInt() != battery) {
                    throw new AssertionError("Same-device live events arrived out of order");
                }
            }
            jdbc.update("""
                    INSERT INTO alarm_rule(rule_id,rule_name,metric,operator,threshold,duration_seconds,
                    alarm_level,enabled) VALUES('live-rule','Live','batteryLevel','GTE',70,0,'WARN',TRUE)
                    """);
            publish(rabbit,json,com.robot.inspect.common.mq.Uplink.ALARM,A,"TELEMETRY",Map.of("batteryLevel",80));
            assertEvent(listener,"ALARM",A);
            socket.sendClose(1000,"reconnect").join();
            listener.closed.get(5,TimeUnit.SECONDS);
            var again=new Listener();
            var current=connect(uri+"?deviceId="+A,viewer,again);
            try (var slow=new java.net.Socket()) {
                slow.setReceiveBufferSize(1024);
                slow.connect(new java.net.InetSocketAddress("127.0.0.1",port));
                slow.setSoTimeout(5000);
                slow.getOutputStream().write(("GET /api/v1/ws?deviceId="+A+" HTTP/1.1\r\nHost: localhost:"+port+
                        "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13"+
                        "\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nAuthorization: Bearer "+token+"\r\n\r\n")
                        .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                var header=new StringBuilder();
                while (!header.toString().endsWith("\r\n\r\n")) {
                    int next=slow.getInputStream().read();
                    if (next<0 || header.length()>4096) throw new AssertionError("Slow client handshake failed");
                    header.append((char)next);
                }
                if (!header.toString().startsWith("HTTP/1.1 101")) throw new AssertionError("Slow client refused");
                var counter=context.getBean(io.micrometer.core.instrument.MeterRegistry.class)
                        .counter("robot.websocket.overloaded");
                for(int index=0;index<180 && counter.count()==0;index++) {
                    live.push(new com.robot.inspect.common.live.LiveEvent("TELEMETRY",A,System.currentTimeMillis(),Map.of("fixture","x".repeat(55000))));
                    assertEvent(again,"TELEMETRY",A);
                }
                if(counter.count()==0) throw new AssertionError("Socket pressure did not reach the bounded queue");
                publish(rabbit,json,com.robot.inspect.common.mq.Uplink.LIVE,A,"HEARTBEAT",Map.of());
                assertEvent(again,"STATUS",A);
                publish(rabbit,json,com.robot.inspect.common.mq.Uplink.ALARM,A,"TELEMETRY",Map.of("batteryLevel",25));
                assertEvent(again,"ALARM",A);
                if (jdbc.queryForObject("SELECT COUNT(*) FROM alarm_record WHERE condition_status='RECOVERED'",
                        Integer.class) != 1) throw new AssertionError("Slow connection delayed alarm consumer");
            }
            String shortToken=io.jsonwebtoken.Jwts.builder().issuer("robot-platform").audience().add("robot-api").and()
                    .subject(id).claim("securityVersion",version).issuedAt(java.util.Date.from(Instant.now()))
                    .expiration(java.util.Date.from(Instant.now().plusSeconds(3)))
                    .signWith(new javax.crypto.spec.SecretKeySpec(java.util.HexFormat.of().parseHex(
                            System.getenv("ROBOT_JWT_SECRET")),"HmacSHA256"),io.jsonwebtoken.Jwts.SIG.HS256).compact();
            var expiring=new Listener();
            connect(uri,shortToken,expiring);
            if(expiring.closed.get(7,TimeUnit.SECONDS)!=1008) throw new AssertionError("Expiry did not close session");
            rejects(uri,shortToken,401);
            jdbc.update("UPDATE sys_user SET security_version=security_version+1 WHERE user_id='ws-viewer'");
            if(again.closed.get(7,TimeUnit.SECONDS)!=1008) throw new AssertionError("Revocation did not close session");
            rejects(uri,viewer,401);
            current.abort();
        }
    }

    private static void publish(org.springframework.amqp.rabbit.core.RabbitTemplate rabbit,
                                com.fasterxml.jackson.databind.ObjectMapper json,String queue,String device,String type,
                                Map<String,Object> payload) throws Exception {
        long now=System.currentTimeMillis();
        if (com.robot.inspect.common.mq.Uplink.LIVE.equals(queue)) {
            queue = com.robot.inspect.common.mq.LiveQueues.destination(
                    Boolean.parseBoolean(System.getenv("ROBOT_WEBSOCKET_PARTITIONED")), device);
        }
        rabbit.convertAndSend(queue,json.writeValueAsBytes(new com.robot.inspect.common.mq.Uplink(
                java.util.UUID.randomUUID().toString(),device,type,now,now,"trace","1.0",payload,"MQTT_VENDOR_A",1,now)));
    }

    private static WebSocket connect(String uri,String token,Listener listener) throws Exception {
        var builder=HTTP.newWebSocketBuilder();
        if(token!=null) builder.header("Authorization","Bearer "+token);
        return builder.buildAsync(URI.create(uri),listener).get(6,TimeUnit.SECONDS);
    }

    private static void rejects(String uri,String token,int status) throws Exception {
        try {
            connect(uri,token,new Listener()).abort();
        } catch(java.util.concurrent.ExecutionException failure) {
            if(failure.getCause() instanceof WebSocketHandshakeException denied
                    && denied.getResponse().statusCode()==status) return;
            throw failure;
        }
        throw new AssertionError("Expected handshake rejection "+status);
    }

    private static String assertEvent(Listener listener,String type,String device) throws Exception {
        String message=listener.messages.poll(8,TimeUnit.SECONDS);
        if(message==null || !message.contains("\"type\":\""+type+"\"")
                || !message.contains("\"deviceId\":\""+device+"\"")) throw new AssertionError("Missing or misrouted "+type);
        return message;
    }

    private static final class Listener implements WebSocket.Listener {
        private final LinkedBlockingQueue<String> messages=new LinkedBlockingQueue<>();
        private final StringBuilder pending=new StringBuilder();
        private final CompletableFuture<Integer> closed=new CompletableFuture<>();
        @Override public java.util.concurrent.CompletionStage<?> onText(WebSocket socket,CharSequence text,boolean last) {
            pending.append(text);
            if(last) {
                messages.add(pending.toString());
                pending.setLength(0);
            }
            socket.request(1);
            return null;
        }
        @Override public java.util.concurrent.CompletionStage<?> onClose(WebSocket socket,int status,String reason) {
            closed.complete(status);
            return null;
        }
    }
}
