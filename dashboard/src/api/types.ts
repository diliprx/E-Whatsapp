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

export type Profit = { revenue: number; cogs: number; grossProfit: number; grossMarginPercent: number | null; writeOffs: number; expenses: number; overShort: number; netProfit: number; unCostedItems: number; note: string | null }
export type LedgerAccount = { code: string; name: string; type: string; debit: number; credit: number }
export type LedgerReport = { accounts: LedgerAccount[]; totalDebit: number; totalCredit: number; balanced: boolean }
export type ValuationLine = { productId: string; sku: string; name: string; onHandBase: number; baseUnit: string; unitCost: number | null; value: number; costed: boolean }
export type Valuation = { lines: ValuationLine[]; physicalValue: number; ledgerInventoryBalance: number; variance: number; unCostedProducts: number }
export type Expense = { id: string; category: string; amount: number; paidVia: string; expenseDate: string; description: string; receiptRef: string | null; voided: boolean; createdAt: string }
export type Supplier = { id: string; name: string; contactName: string | null; phone: string | null; notes: string | null; active: boolean }
export type Purchase = { id: string; type: string; supplierId: string | null; paidVia: string | null; invoiceNo: string | null; purchaseDate: string; total: number; voided: boolean; createdAt: string }
export type Reconciliation = { id: string; account: string; asOf: string; statementBalance: number; ledgerBalance: number; difference: number; status: string; note: string | null; adjustmentPosted: boolean; createdAt: string }

export type Coupon = { id: string; code: string; description: string | null; kind: 'PERCENT' | 'FLAT'; value: number; minOrder: number | null; maxDiscount: number | null; validFrom: string | null; validTo: string | null; totalLimit: number | null; perCustomerLimit: number; firstOrderOnly: boolean; active: boolean; reserved: number; confirmed: number; discountGiven: number }
export type Redemption = { orderNo: string; amount: number; status: string; at: string }
export type LoyaltyView = { customerId: string; balance: number; lifetimeEarned: number; recent: { type: string; points: number; balanceAfter: number; orderNo: string | null; reason: string | null; at: string }[] }
export type Refund = { id: string; orderId: string; orderNo: string; amount: number; status: string; reason: string; requestedBy: string; decidedBy: string | null; selfApproved: boolean; payoutReference: string | null; createdAt: string }
