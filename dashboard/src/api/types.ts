// Shapes returned by the backend (see the Java records). Money arrives as JSON numbers and is only DISPLAYED here;
// every amount that matters is recalculated and enforced by the server.
export type SessionState = 'PENDING_PASSWORD_CHANGE' | 'PENDING_MFA_ENROLL' | 'PENDING_MFA_VERIFY' | 'ACTIVE'

export type Me = { userId: string; email: string; displayName: string; roles: string[]; permissions: string[]; mfaVerifiedAt: string | null }

export type OrderStatus = 'PENDING_PAYMENT' | 'CONFIRMED' | 'PREPARING' | 'READY' | 'OUT_FOR_DELIVERY' | 'DELIVERY_FAILED' | 'DELIVERED' | 'COMPLETED' | 'CANCELLED' | 'EXPIRED'

export type OrderSummary = { id: string; orderNo: string; status: OrderStatus; fulfilmentType: 'PICKUP' | 'DELIVERY'; total: number; createdAt: string }
export type OrderItem = { productId: string; sku: string; name: string; quantityBase: number; baseUnit: string; unitPrice: number; lineTotal: number; lineTax: number }
export type OrderView = {
  id: string; orderNo: string; customerId: string; status: OrderStatus; fulfilmentType: 'PICKUP' | 'DELIVERY'; subtotal: number; taxIncluded: number; deliveryFee: number
  total: number; expiresAt: string; assignedTo: string | null; refundRequired: boolean; deliveryAddress: string | null; items: OrderItem[]; discountTotal: number
}

export type PaymentStatus = 'SUBMITTED' | 'VERIFIED' | 'REJECTED'
export type Payment = {
  id: string; orderId: string; orderNo: string; orderTotal: number; source: string; method: string; status: PaymentStatus; claimedRef: string | null; bankReference: string | null
  amount: number | null; verifiedBy: string | null; verifiedAt: string | null; rejectReason: string | null; createdAt: string
}

export type ConvSummary = { id: string; customerId: string; handover: 'BOT' | 'HUMAN'; assignedTo: string | null; lastInboundAt: string | null; state: string }
export type ChatMessage = { id: string; direction: 'IN' | 'OUT'; type: string; text: string; status: string; sentBy: string | null; createdAt: string }

export type Product = {
  id: string; sku: string; categoryId: string; name: string; description: string | null; unitType: string; baseUnit: string; priceUnitQty: number; sellingPrice: number | null
  costPrice: number | null; taxClass: string | null; gstRate: number | null; hsnCode: string | null; active: boolean; priceUpdatedAt: string | null; taxConfigured: boolean
}
export type StockRow = { product_id: string; sku: string; name: string; unit_type: string; active: boolean; on_hand: number; reserved: number; available: number; reorder_threshold: number; low_stock: boolean }

export type StaffUser = { id: string; email: string; displayName: string; status: string; roles: string[] }
export type AuditRow = { seq: number; occurred_at: string; actor_label: string | null; action: string; entity_type: string | null; entity_id: string | null; details: string | null; request_id: string | null }
export type SecurityEventRow = { id: string; occurred_at: string; event_type: string; severity: string; ip: string | null; details: string | null; request_id: string | null }
export type CustomerRow = { id: string; maskedPhone: string; language: string; marketingConsent: boolean; status: string }
export type DeliveryZone = { id: string; name: string; pincodes: string[]; fee: number; minOrder: number | null; freeAbove: number | null; active: boolean }
