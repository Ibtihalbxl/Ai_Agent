package com.example.taf.dto;

import java.util.List;

public record ChatMessageViewDto(
        String role,
        String content,
        List<SourceSnippetDto> sources,
        String imagePreview
) {
}
