package com.robot.inspect.telemetry.storage;

import com.robot.inspect.telemetry.application.TelemetryRepository;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.mq.Uplink;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

@Service
@ConditionalOnProperty(name = "robot.telemetry.enabled", havingValue = "true")
public class TelemetryStore implements TelemetryRepository {
    private static final DefaultRedisScript<Long> LATEST = new DefaultRedisScript<>("""
            local old=redis.call('hmget',KEYS[1],'generation','sequence','timestamp')
            local function less(a,b)
                if #a ~= #b then return #a < #b end
                return a < b
            end
            if old[1] and (less(ARGV[1],old[1]) or (ARGV[1]==old[1] and
               (not less(old[2],ARGV[2]) or less(ARGV[3],old[3])))) then return 0 end
            redis.call('hset',KEYS[1],'generation',ARGV[1],'sequence',ARGV[2],
               'timestamp',ARGV[3],'data',ARGV[4])
            return redis.call('expire',KEYS[1],ARGV[5])
            """, Long.class);
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final URI endpoint;
    private final String authorization;
    private final ObjectMapper json;
    private final StringRedisTemplate redis;
    private final int ttl;
    private final String database;

    public TelemetryStore(ObjectMapper json, StringRedisTemplate redis,
                   @Value("${robot.telemetry.url:http://127.0.0.1:16041/rest/sql}") URI endpoint,
                   @Value("${robot.telemetry.user}") String user,
                   @Value("${robot.telemetry.password}") String password,
                   @Value("${robot.telemetry.database:robot_telemetry}") String database,
                   @Value("${robot.telemetry.keep-days:30}") int keep,
                   @Value("${robot.telemetry.ttl-seconds:60}") int ttl) {
        if (!database.matches("[a-z][a-z0-9_]{0,30}") || keep < 1 || ttl < 1) {
            throw new IllegalArgumentException("Invalid telemetry configuration");
        }
        this.json = json;
        this.redis = redis;
        this.endpoint = endpoint;
        this.database = database;
        this.ttl = ttl;
        authorization = "Basic " + Base64.getEncoder().encodeToString((user+":"+password).getBytes(StandardCharsets.UTF_8));
        sql("CREATE DATABASE IF NOT EXISTS " + database + " KEEP " + keep);
        sql("CREATE STABLE IF NOT EXISTS " + database
                + ".st_robot_battery (ts TIMESTAMP,battery_level INT,charging_status BOOL,sequence BIGINT) TAGS(device_id BINARY(64))");
        sql("CREATE STABLE IF NOT EXISTS " + database
                + ".st_robot_position (ts TIMESTAMP,x DOUBLE,y DOUBLE,theta DOUBLE,sequence BIGINT) TAGS(device_id BINARY(64))");
        sql("CREATE STABLE IF NOT EXISTS " + database
                + ".st_env_metric (ts TIMESTAMP,metric BINARY(32),`value` DOUBLE,unit BINARY(16),sequence BIGINT) TAGS(device_id BINARY(64))");
    }

    private record Sample(Uplink event, String metric, String stable, String values, Map<String, Object> latest) {}

    @Override
    public void accept(List<Uplink> events) {
        var samples = events.stream().flatMap(event -> samples(event).stream()).toList();
        if (samples.isEmpty()) {
            return;
        }
        var groups = samples.stream().collect(java.util.stream.Collectors.groupingBy(
                sample -> table(sample.event().deviceId(), sample.metric()), java.util.LinkedHashMap::new,
                java.util.stream.Collectors.toList()));
        var insert = new StringBuilder("INSERT INTO ");
        groups.forEach((table, rows) -> {
            var first = rows.getFirst();
            insert.append(table).append(" USING ").append(database).append('.').append(first.stable())
                    .append(" TAGS ('").append(first.event().deviceId()).append("') VALUES ");
            rows.forEach(row -> insert.append('(').append(row.event().timestamp()).append(',')
                    .append(row.values()).append(',').append(row.event().sequence()).append(") "));
        });
        sql(insert.toString());
        for (var sample : samples) {
            var event = sample.event();
            var snapshot = json.valueToTree(sample.latest());
            ((com.fasterxml.jackson.databind.node.ObjectNode) snapshot).put("timestamp", event.timestamp())
                    .put("sequence", event.sequence()).put("credentialVersion", event.credentialVersion());
            redis.execute(LATEST, List.of(key(event.deviceId(), sample.metric())),
                    Integer.toString(event.credentialVersion()), Long.toString(event.sequence()),
                    Long.toString(event.timestamp()), snapshot.toString(), Integer.toString(ttl));
        }
    }

    private List<Sample> samples(Uplink event) {
        if (!"TELEMETRY".equals(event.messageType())) {
            return List.of();
        }
        checkDevice(event.deviceId());
        if (event.timestamp() <= 0 || event.sequence() <= 0 || event.credentialVersion() <= 0) {
            throw new IllegalArgumentException("Invalid telemetry envelope");
        }
        var samples = new java.util.ArrayList<Sample>();
        var payload = event.payload();
        if (payload.containsKey("batteryLevel")) {
            Object level = payload.get("batteryLevel");
            if (!(level instanceof Integer battery) || battery < 0 || battery > 100) {
                throw new IllegalArgumentException("Invalid battery");
            }
            Object charging = payload.get("charging");
            if (charging != null && !(charging instanceof Boolean)) {
                throw new IllegalArgumentException("Invalid charging status");
            }
            var value = new java.util.LinkedHashMap<String, Object>();
            value.put("batteryLevel", battery);
            if (charging != null) value.put("charging", charging);
            samples.add(new Sample(event, "battery", "st_robot_battery", battery + "," + charging, value));
        }
        if (payload.containsKey("x") || payload.containsKey("y") || payload.containsKey("theta")) {
            double x = number(payload.get("x")), y = number(payload.get("y")), theta = number(payload.get("theta"));
            samples.add(new Sample(event, "position", "st_robot_position", x+","+y+","+theta,
                    Map.of("x", x, "y", y, "theta", theta)));
        }
        if (payload.containsKey("metric")) {
            String metric = checkedMetric(String.valueOf(payload.get("metric")));
            String unit = String.valueOf(payload.get("unit"));
            if (!unit.matches("[A-Za-z0-9%_/-]{1,16}") || "null".equals(unit)
                    || List.of("battery", "position").contains(metric)) {
                throw new IllegalArgumentException("Invalid environmental metric");
            }
            double value = number(payload.get("value"));
            samples.add(new Sample(event, metric, "st_env_metric", "'"+metric+"',"+value+",'"+unit+"'",
                    Map.of("metric", metric, "value", value, "unit", unit)));
        }
        return samples;
    }

    @Override
    public JsonNode latest(String device, String metric) {
        checkDevice(device);
        checkedMetric(metric);
        Object data = redis.opsForHash().get(key(device, metric), "data");
        return data == null ? json.nullNode() : parse(data.toString());
    }

    @Override
    public JsonNode history(String device, String metric, long start, long end, Integer windowSeconds) {
        checkDevice(device);
        checkedMetric(metric);
        if (start <= 0 || end <= start || end-start > Duration.ofDays(7).toMillis()
                || (windowSeconds != null && (windowSeconds < 1 || windowSeconds > 86400))) {
            throw new IllegalArgumentException("Invalid history window");
        }
        String projection = switch (metric) {
            case "battery" -> windowSeconds == null ? "ts,battery_level,charging_status,sequence"
                    : "_wstart,AVG(battery_level),COUNT(*)";
            case "position" -> windowSeconds == null ? "ts,x,y,theta,sequence" : "_wstart,AVG(x),AVG(y),AVG(theta),COUNT(*)";
            default -> windowSeconds == null ? "ts,metric,`value`,unit,sequence" : "_wstart,AVG(`value`),COUNT(*)";
        };
        String stable = switch (metric) {
            case "battery" -> "st_robot_battery";
            case "position" -> "st_robot_position";
            default -> "st_env_metric";
        };
        return sql("SELECT " + projection + " FROM " + database + "." + stable
                + " WHERE device_id='" + device + "' AND ts>=" + start + " AND ts<" + end
                + ("st_env_metric".equals(stable) ? " AND metric='" + metric + "'" : "")
                + (windowSeconds == null ? " ORDER BY ts" : " INTERVAL(" + windowSeconds + "s)") + " LIMIT 1000").path("data");
    }

    private String table(String device, String metric) {
        return database + ".t_" + device.substring(3) + "_" + metric;
    }

    private static String key(String device, String metric) {
        return "robot:telemetry:" + device + ":" + metric;
    }

    private static void checkDevice(String device) {
        if (!device.matches("rb-[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid device ID");
    }

    private static String checkedMetric(String metric) {
        if (!metric.matches("[a-z][a-z0-9_]{0,31}")) throw new IllegalArgumentException("Invalid metric");
        return metric;
    }

    private static double number(Object value) {
        if (!(value instanceof Number numeric) || !Double.isFinite(numeric.doubleValue())) {
            throw new IllegalArgumentException("Invalid numeric sample");
        }
        return numeric.doubleValue();
    }

    private JsonNode parse(String body) {
        try {
            return json.readTree(body);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid telemetry response", invalid);
        }
    }

    private JsonNode sql(String query) {
        try {
            var response = http.send(HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(5))
                    .header("Authorization", authorization).POST(HttpRequest.BodyPublishers.ofString(query)).build(),
                    HttpResponse.BodyHandlers.ofString());
            var result = parse(response.body());
            if (response.statusCode() != 200 || result.path("code").asInt(-1) != 0) {
                throw new IllegalStateException("TDengine rejected request, code " + result.path("code").asInt(-1));
            }
            return result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("TDengine request interrupted", interrupted);
        } catch (java.io.IOException unavailable) {
            throw new IllegalStateException("TDengine request failed", unavailable);
        }
    }
}
