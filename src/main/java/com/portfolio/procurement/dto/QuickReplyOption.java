package com.portfolio.procurement.dto;

import java.util.ArrayList;
import java.util.List;

public record QuickReplyOption(String label, String message) {

    public static final int MAX_QUICK_REPLIES = 4;
    public static final int MAX_LABEL_LENGTH = 60;
    public static final int MAX_MESSAGE_LENGTH = 500;

    public QuickReplyOption {
        label = sanitizeAndTruncate(label, MAX_LABEL_LENGTH);
        message = sanitizeAndTruncate(message, MAX_MESSAGE_LENGTH);
    }

    public static List<QuickReplyOption> sanitizeList(List<QuickReplyOption> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        List<QuickReplyOption> result =
                new ArrayList<>(Math.min(candidates.size(), MAX_QUICK_REPLIES));
        for (QuickReplyOption candidate : candidates) {
            if (candidate == null
                    || candidate.label() == null
                    || candidate.label().isBlank()
                    || candidate.message() == null
                    || candidate.message().isBlank()) {
                continue;
            }
            result.add(candidate);
            if (result.size() >= MAX_QUICK_REPLIES) {
                break;
            }
        }
        return List.copyOf(result);
    }

    private static String sanitizeAndTruncate(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        String cleaned = value.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim();
        if (cleaned.length() <= maxLength) {
            return cleaned;
        }
        return cleaned.substring(0, maxLength).trim();
    }
}
