package com.robot.inspect.common.web;

public record PageRequest(int pageNum, int pageSize) {
    public PageRequest {
        if (pageNum < 1 || pageSize < 1 || pageSize > 100) {
            throw new IllegalArgumentException("Invalid page number or page size");
        }
    }

    public static PageRequest of(Integer pageNum, Integer pageSize) {
        return new PageRequest(pageNum == null ? 1 : pageNum, pageSize == null ? 20 : pageSize);
    }

    public long offset() {
        return (long) (pageNum - 1) * pageSize;
    }
}
