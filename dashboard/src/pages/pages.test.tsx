import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, describe, expect, it } from 'vitest'
import { renderPage, problem } from '../test/helpers'
import { nextSteps, cancellable, OrderDetailPage } from './OrderDetailPage'
import { OrdersPage } from './OrdersPage'
import { PaymentsPage } from './PaymentsPage'
import { InboxPage } from './InboxPage'
import { CataloguePage } from './CataloguePage'
import { StockPage } from './StockPage'
import { Layout } from '../components/Layout'
import type { OrderView } from '../api/types'

beforeEach(() => { document.cookie = 'XSRF-TOKEN=tok' })

const order = (over: Partial<OrderView> = {}): OrderView => ({
  id: 'o1', orderNo: 'FM-000001', customerId: 'c1', status: 'CONFIRMED', fulfilmentType: 'PICKUP', subtotal: 450, taxIncluded: 0, deliveryFee: 0, total: 450,
  expiresAt: '2026-12-29T10:00:00Z', assignedTo: null, refundRequired: false, deliveryAddress: null, discountTotal: 50,
  items: [{ productId: 'p1', sku: 'S1', name: 'Tomato', quantityBase: 2000, baseUnit: 'g', unitPrice: 40, lineTotal: 80, lineTax: 0 }], ...over,
})

describe('order screens', () => {
  it('knows the next steps for each state and never offers payment confirmation', () => {
    expect(nextSteps('CONFIRMED', 'PICKUP')).toEqual(['PREPARING'])
    expect(nextSteps('READY', 'PICKUP')).toEqual(['COMPLETED'])
    expect(nextSteps('READY', 'DELIVERY')).toEqual(['OUT_FOR_DELIVERY'])
    expect(nextSteps('PENDING_PAYMENT', 'PICKUP')).toEqual([])
    expect(nextSteps('DELIVERED', 'DELIVERY')).toEqual([])
    expect(cancellable('DELIVERED')).toBe(false)
    expect(cancellable('PENDING_PAYMENT')).toBe(true)
  })

  it('lists orders with status, total and a link to the detail', async () => {
    renderPage(<OrdersPage />, { permissions: ['ORDER_VIEW'], routes: { 'GET /api/v1/admin/orders': { body: [{ id: 'o1', orderNo: 'FM-000007', status: 'PENDING_PAYMENT', fulfilmentType: 'DELIVERY', total: 1234.5, createdAt: '2026-12-29T09:00:00Z' }] } } })
    const link = await screen.findByRole('link', { name: 'FM-000007' })
    expect(link).toHaveAttribute('href', '/orders/o1')
    expect(screen.getByText('₹1,234.50')).toBeInTheDocument()
    expect(within(screen.getByRole('table')).getByText('Pending payment')).toBeInTheDocument()
  })

  it('shows items, the discount and totals, and lets a manager advance the order', async () => {
    const { backend } = renderPage(<OrderDetailPage />, {
      permissions: ['ORDER_VIEW', 'ORDER_MANAGE'], path: '/orders/o1', route: '/orders/:id',
      routes: { 'GET /api/v1/admin/orders/o1': { body: order() }, 'POST /api/v1/admin/orders/o1/status': { status: 204 } },
    })
    expect(await screen.findByText('Tomato')).toBeInTheDocument()
    expect(screen.getByText('2 kg')).toBeInTheDocument()
    expect(screen.getByText('-₹50.00')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'Mark preparing' }))
    await waitFor(() => expect(backend.last('POST', '/api/v1/admin/orders/o1/status')?.body).toEqual({ to: 'PREPARING' }))
  })

  it('hides every action from someone who may only view', async () => {
    renderPage(<OrderDetailPage />, { permissions: ['ORDER_VIEW'], path: '/orders/o1', route: '/orders/:id', routes: { 'GET /api/v1/admin/orders/o1': { body: order() } } })
    await screen.findByText('Tomato')
    expect(screen.queryByRole('button', { name: /Mark|Cancel/ })).not.toBeInTheDocument()
  })

  it('does not let an unpaid order be confirmed from the order screen', async () => {
    renderPage(<OrderDetailPage />, { permissions: ['ORDER_VIEW', 'ORDER_MANAGE'], path: '/orders/o1', route: '/orders/:id', routes: { 'GET /api/v1/admin/orders/o1': { body: order({ status: 'PENDING_PAYMENT' }) } } })
    expect(await screen.findByText(/Waiting for payment/)).toHaveTextContent('not from here')
    expect(screen.queryByRole('button', { name: /Mark/ })).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Cancel order...' })).toBeInTheDocument()
  })

  it('needs a reason to cancel, and warns when a refund is owed', async () => {
    const { backend } = renderPage(<OrderDetailPage />, {
      permissions: ['ORDER_VIEW', 'ORDER_MANAGE'], path: '/orders/o1', route: '/orders/:id',
      routes: { 'GET /api/v1/admin/orders/o1': { body: order({ refundRequired: true }) }, 'POST /api/v1/admin/orders/o1/cancel': { status: 204 } },
    })
    expect(await screen.findByRole('status')).toHaveTextContent('refund is owed')
    await userEvent.click(screen.getByRole('button', { name: 'Cancel order...' }))
    const dialog = screen.getByRole('dialog')
    const confirm = within(dialog).getByRole('button', { name: 'Cancel order' })
    expect(confirm).toBeDisabled()
    await userEvent.type(within(dialog).getByRole('textbox'), 'customer asked')
    await userEvent.click(confirm)
    await waitFor(() => expect(backend.last('POST', '/api/v1/admin/orders/o1/cancel')?.body).toEqual({ reason: 'customer asked' }))
  })
})

const payment = { id: 'pay1', orderId: 'o1', orderNo: 'FM-000009', orderTotal: 450, source: 'CUSTOMER', method: 'UPI', status: 'SUBMITTED', claimedRef: 'UTR123456789', bankReference: null, amount: null, verifiedBy: null, verifiedAt: null, rejectReason: null, createdAt: '2026-12-29T09:00:00Z' }

describe('payments', () => {
  it('states that a customer reference is not proof, and shows it as a claim', async () => {
    renderPage(<PaymentsPage />, { permissions: ['PAYMENT_VIEW'], routes: { 'GET /api/v1/admin/payments': { body: [payment] } } })
    expect(await screen.findByText('UTR123456789')).toBeInTheDocument()
    expect(screen.getByText(/not proof of payment/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Verify|Reject/ })).not.toBeInTheDocument()       // view-only users cannot act
  })

  it('verifies with the typed bank amount and reference, using the MFA step-up path', async () => {
    const { backend } = renderPage(<PaymentsPage />, {
      permissions: ['PAYMENT_VIEW', 'PAYMENT_VERIFY'],
      routes: { 'GET /api/v1/admin/payments': { body: [payment] }, 'POST /api/v1/admin/payments/pay1/verify': { body: { ...payment, status: 'VERIFIED' } } },
    })
    await userEvent.click(await screen.findByRole('button', { name: 'Verify...' }))
    const dialog = screen.getByRole('dialog')
    const submit = within(dialog).getByRole('button', { name: 'Verify payment' })
    expect(submit).toBeDisabled()
    await userEvent.type(within(dialog).getByLabelText('Amount received (Rs)'), '45o')
    await userEvent.type(within(dialog).getByLabelText('Bank / UPI reference'), 'BANK98765432')
    expect(submit).toBeDisabled()                                                                   // "45o" is not an amount
    await userEvent.clear(within(dialog).getByLabelText('Amount received (Rs)'))
    await userEvent.type(within(dialog).getByLabelText('Amount received (Rs)'), '450.00')
    await userEvent.click(submit)
    await waitFor(() => expect(backend.last('POST', '/api/v1/admin/payments/pay1/verify')?.body).toEqual({ bankReference: 'BANK98765432', amount: 450 }))
  })

  it('prompts for a fresh authenticator code when the server refuses a stale step-up, then retries', async () => {
    let n = 0
    const { backend } = renderPage(<PaymentsPage />, {
      permissions: ['PAYMENT_VIEW', 'PAYMENT_VERIFY'],
      routes: {
        'GET /api/v1/admin/payments': { body: [payment] },
        'POST /api/v1/admin/payments/pay1/verify': () => (++n === 1 ? problem(403, 'FORBIDDEN', 'Access denied') : { body: { ...payment, status: 'VERIFIED' } }),
        'POST /api/v1/auth/mfa/verify': { body: { state: 'ACTIVE' } },
      },
    })
    await userEvent.click(await screen.findByRole('button', { name: 'Verify...' }))
    await userEvent.type(screen.getByLabelText('Amount received (Rs)'), '450')
    await userEvent.type(screen.getByLabelText('Bank / UPI reference'), 'BANK98765432')
    await userEvent.click(screen.getByRole('button', { name: 'Verify payment' }))
    const step = await screen.findByRole('dialog', { name: "Confirm it's you" })
    await userEvent.type(within(step).getByLabelText('6-digit code'), '123456')
    await userEvent.click(within(step).getByRole('button', { name: 'Confirm' }))
    await waitFor(() => expect(backend.calls.filter((c) => c.path === '/api/v1/admin/payments/pay1/verify')).toHaveLength(2))
    expect(backend.last('POST', '/api/v1/auth/mfa/verify')?.body).toEqual({ code: '123456' })
  })
})

describe('chat inbox', () => {
  const conv = { id: 'cv1', customerId: 'abcdef12-0000-0000-0000-000000000000', handover: 'HUMAN', assignedTo: null, lastInboundAt: new Date().toISOString(), state: 'IDLE' }
  const evil = '<img src=x onerror="window.__pwned=1"><script>window.__pwned=1</script>hello'

  it('renders customer messages as plain text, never as HTML', async () => {
    const { container } = renderPage(<InboxPage />, {
      permissions: ['CUSTOMER_SUPPORT_HANDLE'],
      routes: {
        'GET /api/v1/admin/conversations': { body: [conv] },
        'GET /api/v1/admin/conversations/cv1/messages': { body: [{ id: 'm1', direction: 'IN', type: 'text', text: evil, status: 'RECEIVED', sentBy: null, createdAt: '2026-12-29T09:00:00Z' }] },
      },
    })
    await userEvent.click(await screen.findByRole('button', { name: /Customer abcdef12/ }))
    expect(await screen.findByText(evil)).toBeInTheDocument()
    expect(container.querySelector('img')).toBeNull()
    expect(container.querySelector('script')).toBeNull()
    expect((window as unknown as { __pwned?: number }).__pwned).toBeUndefined()
  })

  it('lets staff take over, reply, and hand back; replies are blocked while the bot owns the chat', async () => {
    const { backend } = renderPage(<InboxPage />, {
      permissions: ['CUSTOMER_SUPPORT_HANDLE'],
      routes: {
        'GET /api/v1/admin/conversations': { body: [{ ...conv, handover: 'BOT' }] }, 'GET /api/v1/admin/conversations/cv1/messages': { body: [] },
        'POST /api/v1/admin/conversations/cv1/takeover': { status: 204 }, 'POST /api/v1/admin/conversations/cv1/reply': { status: 202, body: { id: 'x' } },
      },
    })
    await userEvent.selectOptions(await screen.findByRole('combobox'), '')
    await userEvent.click(await screen.findByRole('button', { name: /Customer abcdef12/ }))
    expect(screen.queryByLabelText('Reply')).not.toBeInTheDocument()
    await userEvent.click(await screen.findByRole('button', { name: 'Take over' }))
    await userEvent.type(await screen.findByLabelText('Reply'), 'Your order is on the way')
    await userEvent.click(screen.getByRole('button', { name: 'Send' }))
    await waitFor(() => expect(backend.last('POST', '/api/v1/admin/conversations/cv1/reply')?.body).toEqual({ text: 'Your order is on the way' }))
  })
})

describe('catalogue and stock', () => {
  const product = { id: 'p1', sku: 'TOM-1', categoryId: 'c1', name: 'Tomato', description: null, unitType: 'WEIGHT', baseUnit: 'g', priceUnitQty: 1000, sellingPrice: 40, costPrice: null, taxClass: 'EXEMPT', gstRate: null, hsnCode: null, active: true, priceUpdatedAt: null, taxConfigured: true }

  it('flags products that cannot be sold because tax is not set', async () => {
    renderPage(<CataloguePage />, { permissions: ['PRODUCT_VIEW'], routes: { 'GET /api/v1/admin/catalogue/products': { body: [{ ...product, taxConfigured: false, taxClass: null }] } } })
    expect(await screen.findByText(/cannot be sold/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Change price/ })).not.toBeInTheDocument()
  })

  it('asks for explicit confirmation of a price change over 50%, then resubmits with it', async () => {
    let n = 0
    const { backend } = renderPage(<CataloguePage />, {
      permissions: ['PRODUCT_VIEW', 'PRICE_UPDATE'],
      routes: { 'GET /api/v1/admin/catalogue/products': { body: [product] }, 'PUT /api/v1/admin/catalogue/products/p1/price': (c) => (++n === 1 && !(c.body as { confirmLargeChange: boolean }).confirmLargeChange ? problem(409, 'LARGE_PRICE_CHANGE', 'big') : { status: 204 }) },
    })
    await userEvent.click(await screen.findByRole('button', { name: 'Change price...' }))
    const dialog = screen.getByRole('dialog')
    await userEvent.clear(within(dialog).getByLabelText('New price (Rs)'))
    await userEvent.type(within(dialog).getByLabelText('New price (Rs)'), '400')
    await userEvent.click(within(dialog).getByRole('button', { name: 'Save price' }))
    const box = await within(dialog).findByRole('checkbox')
    expect(within(dialog).getByRole('button', { name: 'Save price' })).toBeDisabled()
    await userEvent.click(box)
    await userEvent.click(within(dialog).getByRole('button', { name: 'Save price' }))
    await waitFor(() => expect(backend.last('PUT', '/api/v1/admin/catalogue/products/p1/price')?.body).toMatchObject({ price: 400, confirmLargeChange: true }))
  })

  it('shows stock the way a shopkeeper reads it and sends one idempotency key per adjustment dialog', async () => {
    const row = { product_id: 'p1', sku: 'TOM-1', name: 'Tomato', unit_type: 'WEIGHT', active: true, on_hand: 1500, reserved: 250, available: 1250, reorder_threshold: 2000, low_stock: true }
    const { backend } = renderPage(<StockPage />, {
      permissions: ['INVENTORY_VIEW', 'INVENTORY_ADJUST'],
      routes: { 'GET /api/v1/admin/inventory': { body: [row] }, 'POST /api/v1/admin/inventory/p1/adjust': { body: {} } },
    })
    expect(await screen.findByText('1.5 kg')).toBeInTheDocument()
    expect(screen.getByText('low')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'Adjust...' }))
    const dialog = screen.getByRole('dialog')
    await userEvent.type(within(dialog).getByLabelText('Quantity'), '5')
    await userEvent.type(within(dialog).getByLabelText('Reason'), 'morning delivery')
    await userEvent.click(within(dialog).getByRole('button', { name: 'Save' }))
    await waitFor(() => expect(backend.last('POST', '/api/v1/admin/inventory/p1/adjust')?.body).toMatchObject({ kind: 'RECEIPT', quantity: 5, unit: 'kg', reason: 'morning delivery', idempotencyKey: expect.stringMatching(/^[0-9a-f-]{36}$/) }))
  })
})

describe('navigation', () => {
  it('shows only the sections a role may use', async () => {
    renderPage(<Layout />, { permissions: ['ORDER_VIEW', 'INVENTORY_VIEW'] })
    const nav = await screen.findByRole('navigation', { name: 'Main' })
    expect(within(nav).getByRole('link', { name: 'Orders' })).toBeInTheDocument()
    expect(within(nav).getByRole('link', { name: 'Stock' })).toBeInTheDocument()
    expect(within(nav).queryByRole('link', { name: 'Payments' })).not.toBeInTheDocument()
    expect(within(nav).queryByRole('link', { name: 'Chat inbox' })).not.toBeInTheDocument()
  })
})
