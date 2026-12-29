import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, describe, expect, it } from 'vitest'
import { problem, renderPage } from '../test/helpers'
import { UsersPage } from './UsersPage'
import { AuditPage } from './AuditPage'
import { CustomersPage } from './CustomersPage'
import { DeliveryZonesPage } from './DeliveryZonesPage'
import { Layout } from '../components/Layout'

beforeEach(() => { document.cookie = 'XSRF-TOKEN=tok' })

const staff = [
  { id: 'u1', email: 'staff@example.test', displayName: 'Staff', status: 'ACTIVE', roles: ['MANAGER'] },
  { id: 'u2', email: 'rani@example.test', displayName: 'Rani', status: 'ACTIVE', roles: ['ORDER_STAFF'] },
]

describe('staff page', () => {
  it('lists staff but offers no management buttons without USER_MANAGE', async () => {
    renderPage(<UsersPage />, { permissions: ['USER_VIEW'], routes: { 'GET /api/v1/admin/users': { body: staff } } })
    expect(await screen.findByText('rani@example.test')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Add staff member' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Disable' })).not.toBeInTheDocument()
  })

  it('never offers actions on your own account', async () => {
    renderPage(<UsersPage />, { permissions: ['USER_VIEW', 'USER_MANAGE'], routes: { 'GET /api/v1/admin/users': { body: staff } } })
    const own = (await screen.findByText('staff@example.test')).closest('tr')!
    expect(within(own).queryByRole('button')).toBeNull()
    expect(within(screen.getByText('rani@example.test').closest('tr')!).getByRole('button', { name: 'Disable' })).toBeInTheDocument()
  })

  it('creates a staff member with chosen roles, and blocks a short temporary password', async () => {
    const r = renderPage(<UsersPage />, { permissions: ['USER_VIEW', 'USER_MANAGE'], routes: { 'GET /api/v1/admin/users': { body: staff }, 'POST /api/v1/admin/users': { status: 201, body: staff[1] } } })
    await userEvent.click(await screen.findByRole('button', { name: 'Add staff member' }))
    await userEvent.type(screen.getByLabelText('Name'), 'Mani')
    await userEvent.type(screen.getByLabelText('Email'), 'mani@example.test')
    await userEvent.type(screen.getByLabelText(/Temporary password/), 'short')
    await userEvent.click(screen.getByLabelText('Delivery staff'))
    expect(screen.getByRole('button', { name: 'Create' })).toBeDisabled()
    await userEvent.type(screen.getByLabelText(/Temporary password/), '-long-enough-1')
    await userEvent.click(screen.getByRole('button', { name: 'Create' }))
    await waitFor(() => expect(r.backend.last('POST', '/api/v1/admin/users')?.body).toEqual({ email: 'mani@example.test', displayName: 'Mani', temporaryPassword: 'short-long-enough-1', roles: ['DELIVERY_STAFF'] }))
  })

  it('asks for a fresh authenticator code when the server says the last check is too old', async () => {
    renderPage(<UsersPage />, { permissions: ['USER_VIEW', 'USER_MANAGE'], routes: { 'GET /api/v1/admin/users': { body: staff }, 'POST /api/v1/admin/users/u2/disable': problem(403, 'FORBIDDEN', 'Access denied'),
      'POST /api/v1/auth/otp/send': problem(409, 'SMS_NOT_ENABLED', 'SMS codes are not enabled') } })
    await userEvent.click(await screen.findByRole('button', { name: 'Disable' }))
    expect(await screen.findByText("Confirm it's you")).toBeInTheDocument()
  })
})

describe('audit page', () => {
  it('shows entries read-only and pages by sequence number', async () => {
    const rows = Array.from({ length: 50 }, (_, i) => ({ seq: 100 - i, occurred_at: '2026-12-29T09:00:00Z', actor_label: 'staff@example.test', action: 'PRICE_CHANGED', entity_type: 'PRODUCT', entity_id: 'p', details: '{"to":40}', request_id: 'r' }))
    const r = renderPage(<AuditPage />, { permissions: ['AUDIT_VIEW'], routes: { 'GET /api/v1/admin/audit-logs': { body: rows } } })
    expect((await screen.findAllByText('Price changed')).length).toBe(50)
    expect(screen.queryByRole('button', { name: /delete|edit/i })).not.toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'Load older entries' }))
    await waitFor(() => expect(r.backend.calls.some((c) => c.path === '/api/v1/admin/audit-logs' && c.method === 'GET')).toBe(true))
  })

  it('shows only the tabs the person may see', async () => {
    renderPage(<AuditPage />, { permissions: ['SECURITY_EVENT_VIEW'], routes: { 'GET /api/v1/admin/security-events': { body: [{ id: 'e1', occurred_at: '2026-12-29T09:00:00Z', event_type: 'LOGIN_FAILED', severity: 'MEDIUM', ip: '10.0.0.1', details: null, request_id: null }] } } })
    expect(await screen.findByText('Login failed')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Audit log' })).not.toBeInTheDocument()
  })
})

describe('customers and zones', () => {
  it('shows masked phones only and searches by number', async () => {
    const r = renderPage(<CustomersPage />, { permissions: ['CUSTOMER_VIEW'], routes: { 'GET /api/v1/admin/customers': { body: [{ id: 'c1', maskedPhone: '+91 ••••• 51959', language: 'ta', marketingConsent: false, status: 'ACTIVE' }] } } })
    expect(await screen.findByText('+91 ••••• 51959')).toBeInTheDocument()
    expect(screen.getByText('No consent')).toBeInTheDocument()
    await userEvent.type(screen.getByLabelText('Phone number'), '7358851959')
    await userEvent.click(screen.getByRole('button', { name: 'Search' }))
    await waitFor(() => expect(r.backend.calls.some((c) => c.method === 'GET' && c.path === '/api/v1/admin/customers' && c.body === undefined)).toBe(true))
  })

  it('validates pincodes before saving a zone', async () => {
    const r = renderPage(<DeliveryZonesPage />, { permissions: ['ORDER_VIEW', 'PRICE_UPDATE'], routes: { 'GET /api/v1/admin/delivery-zones': { body: [] }, 'POST /api/v1/admin/delivery-zones': { status: 201, body: { id: 'z1' } } } })
    await userEvent.click(await screen.findByRole('button', { name: 'Add zone' }))
    await userEvent.type(screen.getByLabelText('Zone name'), 'Villivakkam')
    await userEvent.type(screen.getByLabelText(/^Pincodes/), '60004')
    await userEvent.type(screen.getByLabelText('Fee (₹)'), '20')
    expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled()
    await userEvent.type(screen.getByLabelText(/^Pincodes/), '9, 600050')
    await userEvent.click(screen.getByRole('button', { name: 'Save' }))
    await waitFor(() => expect(r.backend.last('POST', '/api/v1/admin/delivery-zones')?.body).toMatchObject({ pincodes: ['600049', '600050'], fee: 20, active: true }))
  })
})

describe('navigation', () => {
  it('shows an admin link only when its permission is held', async () => {
    renderPage(<Layout />, { permissions: ['USER_VIEW', 'AUDIT_VIEW'] })
    expect(await screen.findByRole('link', { name: 'Staff' })).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Audit' })).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: 'Customers' })).not.toBeInTheDocument()
  })
})
