package com.example.taf.dto;

import java.util.List;

public record ChatRequestDto(
        String conversationId,
        String message,
        List<ChatMessageViewDto> history
) {
}
