package edu.sjsu.cmpe172.scheduler.dto;

import java.io.Serializable;
import java.util.List;

public record PageResponse<T>(List<T> items, int page, int size, long totalItems, int totalPages)
        implements Serializable {   // stored in the Redis cache (JDK serialization)

    public static <T> PageResponse<T> of(List<T> items, int page, int size, long totalItems) {
        int totalPages = (int) ((totalItems + size - 1) / size);
        return new PageResponse<>(items, page, size, totalItems, totalPages);
    }
}
