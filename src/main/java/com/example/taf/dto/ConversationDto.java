package com.example.taf.dto;

import java.time.Instant;
import java.util.List;

public record ConversationDto(
        String id,
        String title,
        Instant createdAt,
        Instant updatedAt,
        List<ChatMessageViewDto> messages
) {
}
