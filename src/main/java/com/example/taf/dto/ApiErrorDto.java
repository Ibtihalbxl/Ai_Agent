package com.example.taf.dto;

import java.time.Instant;

public record ApiErrorDto(String message, Instant timestamp) {
}
