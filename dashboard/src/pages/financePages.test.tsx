import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, describe, expect, it } from 'vitest'
import { problem, renderPage } from '../test/helpers'
import { FinancePage } from './FinancePage'
import { ExpensesPage } from './ExpensesPage'
import { PurchasesPage } from './PurchasesPage'
import { ReconciliationPage } from './ReconciliationPage'

beforeEach(() => { document.cookie = 'XSRF-TOKEN=tok' })

const profit = { revenue: 10000, cogs: 6000, grossProfit: 4000, grossMarginPercent: 40, writeOffs: 100, expenses: 500, overShort: 0, netProfit: 3400, unCostedItems: 0, note: null }

describe('finance reports', () => {
  it('shows server-computed profit and warns loudly about un-costed sales', async () => {
    renderPage(<FinancePage />, { permissions: ['FINANCE_VIEW'], routes: { 'GET /api/v1/admin/reports/profit': { body: { ...profit, unCostedItems: 3 } } } })
    expect(await screen.findByText('₹3,400.00')).toBeInTheDocument()
    expect(screen.getByRole('alert')).toHaveTextContent('3 sold item(s) had no known cost')
    expect(screen.getByText(/Gross margin: 40%/)).toBeInTheDocument()
  })

  it('does not call the server for an impossible date range', async () => {
    const r = renderPage(<FinancePage />, { permissions: ['FINANCE_VIEW'], routes: { 'GET /api/v1/admin/reports/profit': { body: profit } } })
    await screen.findByText('₹3,400.00')
    const from = screen.getByLabelText('From'); const to = screen.getByLabelText('To')
    r.backend.calls.length = 0
    await userEvent.clear(to)
    expect(await screen.findByRole('alert')).toHaveTextContent('start date')
    expect(r.backend.calls.filter((c) => c.path.includes('/profit'))).toHaveLength(0)
    expect(from).toBeInTheDocument()
  })

  it('flags a ledger whose debits and credits differ', async () => {
    renderPage(<FinancePage />, { permissions: ['FINANCE_VIEW'], routes: {
      'GET /api/v1/admin/reports/profit': { body: profit },
      'GET /api/v1/admin/reports/ledger': { body: { accounts: [{ code: '1000', name: 'Cash', type: 'ASSET', debit: 100, credit: 0 }], totalDebit: 100, totalCredit: 90, balanced: false } } } })
    await userEvent.click(await screen.findByRole('button', { name: 'Ledger' }))
    expect(await screen.findByText(/do NOT match/)).toBeInTheDocument()
  })

  it('shows stock value against the books and flags products without a cost', async () => {
    renderPage(<FinancePage />, { permissions: ['FINANCE_VIEW'], routes: {
      'GET /api/v1/admin/reports/profit': { body: profit },
      'GET /api/v1/admin/reports/inventory-valuation': { body: { lines: [{ productId: 'p', sku: 'T1', name: 'Tomato', onHandBase: 5000, baseUnit: 'g', unitCost: null, value: 0, costed: false }], physicalValue: 0, ledgerInventoryBalance: 250, variance: -250, unCostedProducts: 1 } } } })
    await userEvent.click(await screen.findByRole('button', { name: 'Stock value' }))
    expect(await screen.findByText('no cost')).toBeInTheDocument()
    expect(screen.getByRole('alert')).toHaveTextContent('1 product(s)')
  })
})

describe('expenses', () => {
  const rows = [
    { id: 'e1', category: 'RENT', amount: 5000, paidVia: 'BANK', expenseDate: '2026-12-01', description: 'December rent', receiptRef: null, voided: false, createdAt: '2026-12-01T05:00:00Z' },
    { id: 'e2', category: 'OTHER', amount: 40, paidVia: 'CASH', expenseDate: '2026-12-02', description: 'Mistake', receiptRef: null, voided: true, createdAt: '2026-12-02T05:00:00Z' },
  ]
  it('records an expense with a validated amount and offers cancel only where permitted', async () => {
    const r = renderPage(<ExpensesPage />, { permissions: ['FINANCE_VIEW', 'EXPENSE_RECORD'], routes: { 'GET /api/v1/admin/expenses': { body: rows }, 'POST /api/v1/admin/expenses': { status: 201, body: { id: 'e3' } } } })
    expect(await screen.findByText('December rent')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Cancel...' })).not.toBeInTheDocument()          // no EXPENSE_CORRECT
    expect(screen.getByText('cancelled')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'Record expense' }))
    await userEvent.type(screen.getByLabelText('What was it for'), 'Carry bags')
    await userEvent.type(screen.getByLabelText('Amount (₹)'), '12.345')
    expect(screen.getByRole('button', { name: 'Record' })).toBeDisabled()
    await userEvent.clear(screen.getByLabelText('Amount (₹)')); await userEvent.type(screen.getByLabelText('Amount (₹)'), '120.50')
    await userEvent.click(screen.getByRole('button', { name: 'Record' }))
    await waitFor(() => expect(r.backend.last('POST', '/api/v1/admin/expenses')?.body).toMatchObject({ category: 'OTHER', amount: 120.5, paidVia: 'CASH', description: 'Carry bags' }))
  })

  it('needs a written reason to cancel an expense', async () => {
    const r = renderPage(<ExpensesPage />, { permissions: ['FINANCE_VIEW', 'EXPENSE_CORRECT'], routes: { 'GET /api/v1/admin/expenses': { body: rows }, 'POST /api/v1/admin/expenses/e1/void': { status: 204 } } })
    await userEvent.click(await screen.findByRole('button', { name: 'Cancel...' }))
    expect(screen.getByRole('button', { name: 'Cancel expense' })).toBeDisabled()
    await userEvent.type(screen.getByLabelText('Reason'), 'entered twice')
    await userEvent.click(screen.getByRole('button', { name: 'Cancel expense' }))
    await waitFor(() => expect(r.backend.last('POST', '/api/v1/admin/expenses/e1/void')?.body).toEqual({ reason: 'entered twice' }))
  })
})

describe('purchases', () => {
  const routes = {
    'GET /api/v1/admin/purchases': { body: [{ id: 'pu1', type: 'PURCHASE', supplierId: null, paidVia: 'CASH', invoiceNo: 'INV-9', purchaseDate: '2026-12-01', total: 900, voided: false, createdAt: '2026-12-01T05:00:00Z' }] },
    'GET /api/v1/admin/catalogue/products': { body: [{ id: 'p1', sku: 'T1', name: 'Tomato', unitType: 'WEIGHT' }] },
    'GET /api/v1/admin/suppliers': { body: [{ id: 's1', name: 'Kumar Farms', contactName: null, phone: null, notes: null, active: true }] },
    'POST /api/v1/admin/purchases': { status: 201, body: { id: 'pu2' } },
  }
  it('sends exactly what was typed and lets the server work out stock and cost', async () => {
    const r = renderPage(<PurchasesPage />, { permissions: ['FINANCE_VIEW', 'SUPPLIER_MANAGE', 'INVENTORY_ADJUST'], routes })
    expect(await screen.findByText('INV-9')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'Record purchase' }))
    await screen.findByRole('option', { name: 'Tomato' })
    await userEvent.selectOptions(screen.getByLabelText('Product 1'), 'p1')
    await userEvent.type(screen.getByLabelText('Quantity 1'), '20')
    await userEvent.type(screen.getByLabelText('Cost 1'), '600')
    expect(screen.getByText('₹600.00')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'Save purchase' }))
    await waitFor(() => expect(r.backend.last('POST', '/api/v1/admin/purchases')?.body).toMatchObject({ type: 'PURCHASE', paidVia: 'CASH', items: [{ productId: 'p1', quantity: 20, unit: 'kg', lineCost: 600 }] }))
  })

  it('hides recording from people who may only view', async () => {
    renderPage(<PurchasesPage />, { permissions: ['FINANCE_VIEW'], routes })
    expect(await screen.findByText('INV-9')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Record purchase' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Suppliers' })).not.toBeInTheDocument()
  })

  it('shows why a purchase cannot be cancelled once the stock is sold', async () => {
    renderPage(<PurchasesPage />, { permissions: ['FINANCE_VIEW', 'EXPENSE_CORRECT'], routes: { ...routes, 'POST /api/v1/admin/purchases/pu1/void': problem(409, 'STOCK_ALREADY_USED', 'Some of this stock has been sold or reserved.') } })
    await userEvent.click(await screen.findByRole('button', { name: 'Cancel...' }))
    await userEvent.type(screen.getByLabelText('Reason'), 'wrong supplier')
    await userEvent.click(screen.getByRole('button', { name: 'Cancel purchase' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('sold or reserved')
  })
})

describe('cash and bank check', () => {
  it('lists past checks with differences highlighted and records a new one', async () => {
    const r = renderPage(<ReconciliationPage />, { permissions: ['FINANCE_VIEW', 'RECONCILIATION_MANAGE'], routes: {
      'GET /api/v1/admin/reconciliations': { body: [{ id: 'r1', account: 'CASH', asOf: '2026-12-01', statementBalance: 990, ledgerBalance: 1000, difference: -10, status: 'VARIANCE', note: 'small change', adjustmentPosted: false, createdAt: '2026-12-01T05:00:00Z' }] },
      'POST /api/v1/admin/reconciliations': { status: 201, body: {} } } })
    const row = (await screen.findByText('small change')).closest('tr')!
    expect(within(row).getByText('Variance')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'New check' }))
    await userEvent.type(screen.getByLabelText(/Cash you counted/), '1000')
    await userEvent.click(screen.getByRole('button', { name: 'Save check' }))
    await waitFor(() => expect(r.backend.last('POST', '/api/v1/admin/reconciliations')?.body).toMatchObject({ account: 'CASH', statementBalance: 1000, postAdjustment: false }))
  })
})
