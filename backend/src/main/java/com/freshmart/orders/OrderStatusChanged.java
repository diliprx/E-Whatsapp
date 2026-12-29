package com.freshmart.orders;

import java.math.BigDecimal;
import java.util.UUID;

/** Published inside the order transaction; consumers must not assume the transaction has committed unless they listen AFTER_COMMIT. Contains no personal data beyond ids. */
public record OrderStatusChanged(UUID storeId, UUID orderId, String orderNo, UUID customerId, OrderStatus from, OrderStatus to, String fulfilmentType, BigDecimal subtotal) {}
