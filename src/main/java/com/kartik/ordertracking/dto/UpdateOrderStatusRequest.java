package com.kartik.ordertracking.dto;

import com.kartik.ordertracking.model.OrderStatus;
import jakarta.validation.constraints.NotNull;

public record UpdateOrderStatusRequest(
        @NotNull(message = "status is required") OrderStatus status
) {
}
