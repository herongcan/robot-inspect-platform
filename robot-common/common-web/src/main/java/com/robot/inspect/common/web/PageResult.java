package com.robot.inspect.common.web;

import java.util.List;

public record PageResult<T>(long total, List<T> records) {
    public PageResult {
        records = List.copyOf(records);
        if (total < records.size()) {
            throw new IllegalArgumentException("Inconsistent page total");
        }
    }
}
