package com.example.taf.dto;

public record ImageInsightDto(
        String format,
        int width,
        int height,
        String orientation,
        String brightness,
        String dominantTone
) {
}
