package org.vadim.dto;

import jakarta.validation.constraints.NotNull;

import java.time.OffsetDateTime;

public record RemindUpdateDto(
        @NotNull
        Long id,
        String newTitle,
        String newDescription,
        OffsetDateTime newNotifyAt
) {
}
