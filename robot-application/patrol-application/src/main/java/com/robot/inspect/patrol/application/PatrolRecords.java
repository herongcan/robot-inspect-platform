package com.robot.inspect.patrol.application;

import com.robot.inspect.common.web.PageRequest;
import com.robot.inspect.common.web.PageResult;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Arrays;
import java.util.Optional;

@Service
public class PatrolRecords {
    public record Query(String taskId, String deviceId, String routeId, String pointId, String metric,
                        Instant start, Instant end) {
        public Query {
            if (Arrays.asList(taskId, deviceId, routeId, pointId, metric).stream()
                    .anyMatch(value -> value != null && (value.isBlank() || value.length() > 64))
                    || start != null && end != null && !start.isBefore(end)) {
                throw new IllegalArgumentException("Invalid patrol record filter");
            }
        }
    }

    public record Record(String recordId, String taskId, String deviceId, String routeId, String pointId,
                         String metric, String value, String result, String abnormalInfo,
                         String attachmentUrl, Instant detectedAt) {}

    public interface Repository {
        PageResult<Record> find(Query query, PageRequest page);
        Optional<Record> get(String id);
    }

    private final Repository repository;

    public PatrolRecords(Repository repository) {
        this.repository = repository;
    }

    public PageResult<Record> find(Query query, PageRequest page) {
        return repository.find(query, page);
    }

    public Optional<Record> get(String id) {
        return repository.get(id);
    }
}
