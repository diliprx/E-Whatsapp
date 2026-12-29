import { NavLink, Outlet } from 'react-router-dom'
import { useAuth, useMe } from '../auth/AuthContext'
import { can } from '../auth/permissions'
import { Button } from './ui'

const NAV: { to: string; label: string; permission: string }[] = [
  { to: '/orders', label: 'Orders', permission: 'ORDER_VIEW' },
  { to: '/deliveries', label: 'My deliveries', permission: 'DELIVERY_VIEW_ASSIGNED' },
  { to: '/payments', label: 'Payments', permission: 'PAYMENT_VIEW' },
  { to: '/inbox', label: 'Chat inbox', permission: 'CUSTOMER_SUPPORT_HANDLE' },
  { to: '/catalogue', label: 'Catalogue', permission: 'PRODUCT_VIEW' },
  { to: '/stock', label: 'Stock', permission: 'INVENTORY_VIEW' },
  { to: '/refunds', label: 'Refunds', permission: 'PAYMENT_VIEW' },
  { to: '/coupons', label: 'Coupons', permission: 'COUPON_MANAGE' },
  { to: '/finance', label: 'Finance', permission: 'FINANCE_VIEW' },
  { to: '/expenses', label: 'Expenses', permission: 'FINANCE_VIEW' },
  { to: '/purchases', label: 'Purchases', permission: 'SUPPLIER_MANAGE' },
  { to: '/reconciliation', label: 'Cash and bank', permission: 'RECONCILIATION_MANAGE' },
  { to: '/customers', label: 'Customers', permission: 'CUSTOMER_VIEW' },
  { to: '/delivery-zones', label: 'Delivery zones', permission: 'ORDER_VIEW' },
  { to: '/users', label: 'Staff', permission: 'USER_VIEW' },
  { to: '/audit', label: 'Audit', permission: 'AUDIT_VIEW' },
]

export function Layout() {
  const me = useMe()
  const { logout } = useAuth()
  const links = NAV.filter((n) => can(me, n.permission))
  return (
    <div className="flex min-h-screen">
      <nav aria-label="Main" className="w-52 shrink-0 border-r border-slate-200 bg-white p-3">
        <div className="mb-4 px-2 text-lg font-semibold">FreshMart</div>
        <ul className="space-y-1">
          {links.map((n) => (
            <li key={n.to}>
              <NavLink to={n.to} className={({ isActive }) => `block rounded px-2 py-1.5 text-sm ${isActive ? 'bg-emerald-50 font-medium text-emerald-800' : 'hover:bg-slate-100'}`}>{n.label}</NavLink>
            </li>
          ))}
        </ul>
        <div className="mt-8 border-t border-slate-200 pt-3 text-xs text-slate-500">
          <div className="truncate" title={me.email}>{me.displayName || me.email}</div>
          <div>{me.roles.join(', ')}</div>
          <Button variant="ghost" className="mt-2 w-full" onClick={() => void logout()}>Sign out</Button>
        </div>
      </nav>
      <main className="flex-1 p-6"><Outlet /></main>
    </div>
  )
}
