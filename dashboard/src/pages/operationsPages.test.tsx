import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, describe, expect, it } from 'vitest'
import { renderPage } from '../test/helpers'
import { CouponsPage } from './CouponsPage'
import { RefundsPage } from './RefundsPage'
import { DeliveriesPage } from './DeliveriesPage'
import { OrderDetailPage } from './OrderDetailPage'
import { CustomersPage } from './CustomersPage'
import type { OrderView } from '../api/types'

beforeEach(() => { document.cookie = 'XSRF-TOKEN=tok' })

const coupon = { id: 'c1', code: 'WELCOME10', description: null, kind: 'PERCENT', value: 10, minOrder: 200, maxDiscount: 50, validFrom: null, validTo: null, totalLimit: 100, perCustomerLimit: 1, firstOrderOnly: true, active: true, reserved: 2, confirmed: 7, discountGiven: 310 }

describe('coupons', () => {
  it('shows usage and creates a coupon with the capped percentage rule', async () => {
    const r = renderPage(<CouponsPage />, { permissions: ['COUPON_MANAGE'], routes: { 'GET /api/v1/admin/coupons': { body: [coupon] }, 'POST /api/v1/admin/coupons': { status: 201, body: coupon } } })
    expect(await screen.findByText('WELCOME10')).toBeInTheDocument()
    expect(screen.getByText(/10% off, min ₹200.00, up to ₹50.00, first order/)).toBeInTheDocument()
    expect(screen.getByText('7 / 100')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'New coupon' }))
    await userEvent.type(screen.getByLabelText(/^Code/), 'diwali5')
    await userEvent.type(screen.getByLabelText(/^Percent/), '95')
    expect(screen.getByRole('button', { name: 'Create coupon' })).toBeDisabled()                 // > 90% refused before the server is even asked
    await userEvent.clear(screen.getByLabelText(/^Percent/)); await userEvent.type(screen.getByLabelText(/^Percent/), '5')
    await userEvent.click(screen.getByRole('button', { name: 'Create coupon' }))
    await waitFor(() => expect(r.backend.last('POST', '/api/v1/admin/coupons')?.body).toMatchObject({ code: 'DIWALI5', kind: 'PERCENT', value: 5, perCustomerLimit: 1, firstOrderOnly: false }))
  })

  it('stops a coupon', async () => {
    const r = renderPage(<CouponsPage />, { permissions: ['COUPON_MANAGE'], routes: { 'GET /api/v1/admin/coupons': { body: [coupon] }, 'POST /api/v1/admin/coupons/c1/active': { body: { ...coupon, active: false } } } })
    await userEvent.click(await screen.findByRole('button', { name: 'Stop' }))
    await waitFor(() => expect(r.backend.last('POST', '/api/v1/admin/coupons/c1/active')?.body).toEqual({ active: false }))
  })
})

describe('refunds', () => {
  const refund = { id: 'r1', orderId: 'o1', orderNo: 'FM-000009', amount: 450, status: 'REQUESTED', reason: 'cancelled after payment', requestedBy: 'u9', decidedBy: null, selfApproved: false, payoutReference: null, createdAt: '2026-12-29T09:00:00Z' }
  it('lets an approver approve, but not someone who can only view', async () => {
    const view = renderPage(<RefundsPage />, { permissions: ['PAYMENT_VIEW'], routes: { 'GET /api/v1/admin/refunds': { body: [refund] } } })
    expect(await screen.findByText('cancelled after payment')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Approve' })).not.toBeInTheDocument()
    view.unmount()
    const r = renderPage(<RefundsPage />, { permissions: ['PAYMENT_VIEW', 'REFUND_APPROVE'], routes: { 'GET /api/v1/admin/refunds': { body: [refund] }, 'POST /api/v1/admin/refunds/r1/approve': { status: 204 } } })
    await userEvent.click(await screen.findByRole('button', { name: 'Approve' }))
    await userEvent.click(screen.getAllByRole('button', { name: 'Approve' }).at(-1)!)
    await waitFor(() => expect(r.backend.last('POST', '/api/v1/admin/refunds/r1/approve')?.body).toEqual({ note: null }))
  })

  it('needs a payout reference before marking a refund paid', async () => {
    renderPage(<RefundsPage />, { permissions: ['PAYMENT_VIEW', 'PAYMENT_VERIFY'], routes: { 'GET /api/v1/admin/refunds': { body: [{ ...refund, status: 'APPROVED' }] } } })
    await userEvent.click(await screen.findByRole('button', { name: 'Mark paid...' }))
    expect(screen.getByRole('button', { name: 'Mark paid' })).toBeDisabled()
  })
})

describe('deliveries', () => {
  it('lists only my orders and lets me finish a delivery', async () => {
    const detail = { id: 'o1', orderNo: 'FM-000010', status: 'OUT_FOR_DELIVERY', fulfilmentType: 'DELIVERY', total: 300, deliveryAddress: '12 Main Rd', items: [{ productId: 'p', name: 'Tomato' }] }
    const r = renderPage(<DeliveriesPage />, { permissions: ['DELIVERY_VIEW_ASSIGNED'], routes: {
      'GET /api/v1/admin/deliveries/mine': { body: [{ id: 'o1', orderNo: 'FM-000010', status: 'OUT_FOR_DELIVERY', fulfilmentType: 'DELIVERY', total: 300, createdAt: '2026-12-29T09:00:00Z' }] },
      'GET /api/v1/admin/deliveries/o1': { body: detail }, 'POST /api/v1/admin/deliveries/o1/status': { status: 204 } } })
    await userEvent.click(await screen.findByRole('button', { name: /FM-000010/ }))
    expect(await screen.findByText('12 Main Rd')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'Delivered' }))
    await waitFor(() => expect(r.backend.last('POST', '/api/v1/admin/deliveries/o1/status')?.body).toEqual({ to: 'DELIVERED' }))
  })
})

describe('order actions', () => {
  const order = (over: Partial<OrderView> = {}): OrderView => ({ id: 'o1', orderNo: 'FM-000001', customerId: 'c1', status: 'CONFIRMED', fulfilmentType: 'DELIVERY', subtotal: 450, taxIncluded: 0, deliveryFee: 0, total: 450, expiresAt: '2026-12-29T10:00:00Z', assignedTo: null, refundRequired: false, deliveryAddress: 'x', discountTotal: 0, items: [], ...over })
  const open = (o: OrderView, permissions: string[], routes = {}) => renderPage(<OrderDetailPage />, { permissions, path: '/orders/o1', route: '/orders/:id', routes: { 'GET /api/v1/admin/orders/o1': { body: o }, ...routes } })

  it('assigns only active delivery staff', async () => {
    const r = open(order(), ['ORDER_VIEW', 'ORDER_ASSIGN_DELIVERY'], { 'GET /api/v1/admin/users': { body: [
      { id: 'd1', email: 'd@x.test', displayName: 'Dev', status: 'ACTIVE', roles: ['DELIVERY_STAFF'] }, { id: 'd2', email: 'e@x.test', displayName: 'Gone', status: 'DISABLED', roles: ['DELIVERY_STAFF'] }, { id: 'm1', email: 'm@x.test', displayName: 'Boss', status: 'ACTIVE', roles: ['MANAGER'] }] },
      'POST /api/v1/admin/orders/o1/assign': { status: 204 } })
    await userEvent.click(await screen.findByRole('button', { name: 'Assign delivery person...' }))
    await screen.findByRole('option', { name: 'Dev' })
    expect(screen.queryByRole('option', { name: 'Gone' })).not.toBeInTheDocument()
    expect(screen.queryByRole('option', { name: 'Boss' })).not.toBeInTheDocument()
    await userEvent.selectOptions(screen.getByLabelText('Delivery person'), 'd1')
    await userEvent.click(screen.getByRole('button', { name: 'Assign' }))
    await waitFor(() => expect(r.backend.last('POST', '/api/v1/admin/orders/o1/assign')?.body).toEqual({ userId: 'd1' }))
  })

  it('records a UPI payment only with a well-formed bank reference', async () => {
    const r = open(order({ status: 'PENDING_PAYMENT' }), ['ORDER_VIEW', 'PAYMENT_VERIFY'], { 'POST /api/v1/admin/orders/o1/payments/record': { body: {} } })
    await userEvent.click(await screen.findByRole('button', { name: /Record a payment received/ }))
    await userEvent.selectOptions(screen.getByLabelText('How was it paid'), 'UPI')
    await userEvent.type(screen.getByLabelText(/Bank reference/), 'ab12')
    expect(screen.getByRole('button', { name: 'Record payment' })).toBeDisabled()
    await userEvent.clear(screen.getByLabelText(/Bank reference/)); await userEvent.type(screen.getByLabelText(/Bank reference/), 'utr123456789')
    await userEvent.click(screen.getByRole('button', { name: 'Record payment' }))
    await waitFor(() => expect(r.backend.last('POST', '/api/v1/admin/orders/o1/payments/record')?.body).toEqual({ method: 'UPI', bankReference: 'UTR123456789', amount: 450 }))
  })

  it('offers a refund only on a cancelled order that was paid', async () => {
    open(order({ status: 'CONFIRMED' }), ['ORDER_VIEW', 'ORDER_MANAGE'])
    await screen.findByText('FM-000001')
    expect(screen.queryByRole('button', { name: /Request a refund/ })).not.toBeInTheDocument()
  })
  it('shows the refund request on a cancelled paid order and never lets staff type an amount', async () => {
    const r = open(order({ status: 'CANCELLED', refundRequired: true }), ['ORDER_VIEW', 'ORDER_MANAGE'], { 'POST /api/v1/admin/orders/o1/refunds': { status: 201, body: { id: 'r1' } } })
    await userEvent.click(await screen.findByRole('button', { name: /Request a refund/ }))
    await userEvent.type(screen.getByLabelText('Reason'), 'customer cancelled')
    await userEvent.click(screen.getByRole('button', { name: 'Request refund' }))
    await waitFor(() => expect(r.backend.last('POST', '/api/v1/admin/orders/o1/refunds')?.body).toEqual({ reason: 'customer cancelled' }))
  })
})

describe('loyalty points', () => {
  it('adjusts points with a written reason', async () => {
    const r = renderPage(<CustomersPage />, { permissions: ['CUSTOMER_VIEW', 'COUPON_MANAGE'], routes: {
      'GET /api/v1/admin/customers': { body: [{ id: 'c1', maskedPhone: '+91 ••••• 51959', language: 'ta', marketingConsent: true, status: 'ACTIVE' }] },
      'GET /api/v1/admin/loyalty/customers/c1': { body: { customerId: 'c1', balance: 40, lifetimeEarned: 90, recent: [] } },
      'POST /api/v1/admin/loyalty/customers/c1/adjust': { body: { balance: 90 } } } })
    await userEvent.click(await screen.findByRole('button', { name: 'Points' }))
    expect(await screen.findByText(/Balance:/)).toHaveTextContent('40')
    await userEvent.type(screen.getByLabelText('Points (+/-)'), '50')
    await userEvent.type(screen.getByLabelText(/^Reason/), 'goodwill gift')
    await userEvent.click(screen.getByRole('button', { name: 'Adjust points' }))
    await waitFor(() => expect(r.backend.last('POST', '/api/v1/admin/loyalty/customers/c1/adjust')?.body).toEqual({ points: 50, reason: 'goodwill gift' }))
  })
})

describe('privacy', () => {
  const cust = { id: 'c1', maskedPhone: '+91 ••••• 51959', language: 'ta', marketingConsent: true, status: 'ACTIVE' }
  it('hides erasure from anyone who may only export, and needs the typed word before erasing', async () => {
    const view = renderPage(<CustomersPage />, { permissions: ['CUSTOMER_VIEW', 'CUSTOMER_DATA_EXPORT'], routes: { 'GET /api/v1/admin/customers': { body: [cust] } } })
    await userEvent.click(await screen.findByRole('button', { name: 'Privacy...' }))
    expect(screen.getByRole('button', { name: 'Download their data' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Erase this customer' })).not.toBeInTheDocument()
    view.unmount()
    const r = renderPage(<CustomersPage />, { permissions: ['CUSTOMER_VIEW', 'CUSTOMER_DATA_EXPORT', 'CUSTOMER_ERASE'], routes: { 'GET /api/v1/admin/customers': { body: [cust] }, 'POST /api/v1/admin/customers/c1/erase': { status: 204 } } })
    await userEvent.click(await screen.findByRole('button', { name: 'Privacy...' }))
    await userEvent.type(screen.getByLabelText(/^Why/), 'asked by the customer')
    expect(screen.getByRole('button', { name: 'Erase this customer' })).toBeDisabled()
    await userEvent.type(screen.getByLabelText(/Type ERASE/), 'ERASE')
    await userEvent.click(screen.getByRole('button', { name: 'Erase this customer' }))
    await waitFor(() => expect(r.backend.last('POST', '/api/v1/admin/customers/c1/erase')?.body).toEqual({ reason: 'asked by the customer', confirm: 'ERASE' }))
  })
})
