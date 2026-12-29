package com.portfolio.procurement.service;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

public final class PaginationSupport {

    public static final int DEFAULT_LIST_LIMIT = 100;
    public static final int MAX_LIST_LIMIT = 200;

    private PaginationSupport() {}

    public static int clampLimit(int limit) {
        if (limit <= 0) {
            return DEFAULT_LIST_LIMIT;
        }
        return Math.min(limit, MAX_LIST_LIMIT);
    }

    public static int clampPage(int page) {
        return Math.max(page, 0);
    }

    public static Pageable toPageable(int limit, int page) {
        return PageRequest.of(clampPage(page), clampLimit(limit));
    }

    public static Pageable toPageable(int limit, int page, Sort sort) {
        return PageRequest.of(clampPage(page), clampLimit(limit), sort);
    }
}
