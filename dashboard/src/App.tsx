import { BrowserRouter, Navigate, Route, Routes } from 'react-router-dom'
import { AuthProvider, useAuth } from './auth/AuthContext'
import { LoginPage } from './auth/LoginPage'
import { Layout } from './components/Layout'
import { CataloguePage } from './pages/CataloguePage'
import { InboxPage } from './pages/InboxPage'
import { OrderDetailPage } from './pages/OrderDetailPage'
import { OrdersPage } from './pages/OrdersPage'
import { PaymentsPage } from './pages/PaymentsPage'
import { StockPage } from './pages/StockPage'
import { UsersPage } from './pages/UsersPage'
import { AuditPage } from './pages/AuditPage'
import { CustomersPage } from './pages/CustomersPage'
import { DeliveryZonesPage } from './pages/DeliveryZonesPage'
import { FinancePage } from './pages/FinancePage'
import { ExpensesPage } from './pages/ExpensesPage'
import { PurchasesPage } from './pages/PurchasesPage'
import { ReconciliationPage } from './pages/ReconciliationPage'
import { CouponsPage } from './pages/CouponsPage'
import { RefundsPage } from './pages/RefundsPage'
import { DeliveriesPage } from './pages/DeliveriesPage'

function Gate() {
  const { auth } = useAuth()
  if (auth.status === 'loading') return <p className="p-6 text-sm text-slate-500">Loading...</p>
  if (auth.status !== 'active') return <LoginPage />
  return (
    <Routes>
      <Route element={<Layout />}>
        <Route index element={<Navigate to="/orders" replace />} />
        <Route path="orders" element={<OrdersPage />} />
        <Route path="orders/:id" element={<OrderDetailPage />} />
        <Route path="payments" element={<PaymentsPage />} />
        <Route path="inbox" element={<InboxPage />} />
        <Route path="catalogue" element={<CataloguePage />} />
        <Route path="stock" element={<StockPage />} />
        <Route path="customers" element={<CustomersPage />} />
        <Route path="delivery-zones" element={<DeliveryZonesPage />} />
        <Route path="users" element={<UsersPage />} />
        <Route path="audit" element={<AuditPage />} />
        <Route path="finance" element={<FinancePage />} />
        <Route path="expenses" element={<ExpensesPage />} />
        <Route path="purchases" element={<PurchasesPage />} />
        <Route path="reconciliation" element={<ReconciliationPage />} />
        <Route path="coupons" element={<CouponsPage />} />
        <Route path="refunds" element={<RefundsPage />} />
        <Route path="deliveries" element={<DeliveriesPage />} />
        <Route path="*" element={<p className="text-sm text-slate-500">Page not found.</p>} />
      </Route>
    </Routes>
  )
}

export function App() {
  return <BrowserRouter><AuthProvider><Gate /></AuthProvider></BrowserRouter>
}
