package com.anurag.pulsechat.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request body for creating a custom ephemeral pub/sub room.
 */
public record CreateRoomRequest(
        @NotBlank(message = "Room name is required")
        @Size(min = 2, max = 28, message = "Room name must be between 2 and 28 characters")
        String name,

        @Size(max = 120, message = "Description must be 120 characters or fewer")
        String description,

        @Size(max = 8)
        String icon
) {
}
