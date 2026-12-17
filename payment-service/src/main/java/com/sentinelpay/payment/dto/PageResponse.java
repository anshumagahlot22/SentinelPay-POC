package com.sentinelpay.payment.dto;

import org.springframework.data.domain.Page;

import java.util.List;

/**
 * Stable JSON shape for paged results. Spring's {@code PageImpl} JSON is not a stable contract
 * (Spring Data warns about serializing it directly), so the API returns this record instead.
 */
public record PageResponse<T>(List<T> content, int page, int size, long totalElements, int totalPages) {

    public static <T> PageResponse<T> from(Page<T> page) {
        return new PageResponse<>(page.getContent(), page.getNumber(), page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }
}
