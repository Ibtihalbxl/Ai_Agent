package com.example.taf.dto;

import java.util.List;

public record ChatResponseDto(String answer, List<SourceSnippetDto> sources, String conversationId) {
}
