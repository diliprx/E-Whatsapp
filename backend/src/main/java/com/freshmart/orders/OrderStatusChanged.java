package com.freshmart.orders;

import java.util.UUID;

/** Published inside the order transaction; consumers must act AFTER_COMMIT. Contains no personal data beyond ids. */
public record OrderStatusChanged(UUID storeId, UUID orderId, String orderNo, UUID customerId, OrderStatus from, OrderStatus to, String fulfilmentType) {}
