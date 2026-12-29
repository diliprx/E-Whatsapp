import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, describe, expect, it } from 'vitest'
import { AuthProvider, useAuth } from './AuthContext'
import { LoginPage } from './LoginPage'
import { fakeBackend, me, problem } from '../test/helpers'

beforeEach(() => { document.cookie = 'XSRF-TOKEN=tok' })

function App() { const { auth } = useAuth(); return auth.status === 'active' ? <p>welcome {auth.me.displayName}</p> : auth.status === 'loading' ? <p>loading</p> : <LoginPage /> }
const open = () => render(<AuthProvider><App /></AuthProvider>)

describe('sign-in', () => {
  it('signs in with a password when no further step is needed', async () => {
    const b = fakeBackend({ 'GET /api/v1/auth/me': { status: 401 }, 'POST /api/v1/auth/login': { body: { state: 'ACTIVE' } } })
    open()
    await userEvent.type(await screen.findByLabelText('Email'), 'a@b.test')
    await userEvent.type(screen.getByLabelText('Password'), 'correct horse battery')
    b.calls.length = 0
    fakeBackend({ 'GET /api/v1/auth/me': { body: me([]) }, 'POST /api/v1/auth/login': { body: { state: 'ACTIVE' } } })
    await userEvent.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(await screen.findByText('welcome Staff')).toBeInTheDocument()
  })

  it('shows a refusal without hinting which part was wrong', async () => {
    fakeBackend({ 'GET /api/v1/auth/me': { status: 401 }, 'POST /api/v1/auth/login': problem(401, 'BAD_CREDENTIALS', 'Invalid email or password') })
    open()
    await userEvent.type(await screen.findByLabelText('Email'), 'a@b.test')
    await userEvent.type(screen.getByLabelText('Password'), 'x')
    await userEvent.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Invalid email or password')
  })

  it('asks for the authenticator code when MFA is required, and accepts a recovery code instead', async () => {
    const b = fakeBackend({ 'GET /api/v1/auth/me': { status: 401 }, 'POST /api/v1/auth/login': { body: { state: 'PENDING_MFA_VERIFY' } }, 'POST /api/v1/auth/mfa/verify': { body: { state: 'ACTIVE' } } })
    open()
    await userEvent.type(await screen.findByLabelText('Email'), 'a@b.test')
    await userEvent.type(screen.getByLabelText('Password'), 'pw')
    await userEvent.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(await screen.findByLabelText('6-digit code')).toBeInTheDocument()
    await userEvent.click(screen.getByText('Use a recovery code'))
    await userEvent.type(screen.getByLabelText('Recovery code'), 'ABCD-EFGH')
    fakeBackend({ 'GET /api/v1/auth/me': { body: me([]) }, 'POST /api/v1/auth/mfa/verify': (c) => { expect(c.body).toEqual({ recoveryCode: 'ABCD-EFGH' }); return { body: { state: 'ACTIVE' } } } })
    await userEvent.click(screen.getByRole('button', { name: 'Verify' }))
    expect(await screen.findByText('welcome Staff')).toBeInTheDocument()
    expect(b.calls.length).toBeGreaterThan(0)
  })

  it('forces a new password, and will not submit mismatching or short ones', async () => {
    fakeBackend({ 'GET /api/v1/auth/me': { status: 401 }, 'POST /api/v1/auth/login': { body: { state: 'PENDING_PASSWORD_CHANGE' } } })
    open()
    await userEvent.type(await screen.findByLabelText('Email'), 'a@b.test')
    await userEvent.type(screen.getByLabelText('Password'), 'pw')
    await userEvent.click(screen.getByRole('button', { name: 'Sign in' }))
    const btn = await screen.findByRole('button', { name: 'Change password' })
    await userEvent.type(screen.getByLabelText('Current password'), 'old')
    await userEvent.type(screen.getByLabelText(/^New password(?! again)/), 'short')
    await userEvent.type(screen.getByLabelText('New password again'), 'short')
    expect(btn).toBeDisabled()                                                     // under 12 characters
    await userEvent.clear(screen.getByLabelText(/^New password(?! again)/))
    await userEvent.type(screen.getByLabelText(/^New password(?! again)/), 'a-long-enough-passphrase')
    expect(await screen.findByText('The two new passwords do not match.')).toBeInTheDocument()
    expect(btn).toBeDisabled()
  })

  it('shows the setup key, then recovery codes once, and continues only after they are acknowledged', async () => {
    fakeBackend({
      'GET /api/v1/auth/me': { status: 401 }, 'POST /api/v1/auth/login': { body: { state: 'PENDING_MFA_ENROLL' } },
      'POST /api/v1/auth/mfa/enroll/start': { body: { secret: 'JBSWY3DPEHPK3PXP', otpAuthUri: 'otpauth://x' } },
      'POST /api/v1/auth/mfa/enroll/confirm': { body: { state: 'ACTIVE', recoveryCodes: ['AAAA-1111', 'BBBB-2222'] } },
    })
    open()
    await userEvent.type(await screen.findByLabelText('Email'), 'a@b.test')
    await userEvent.type(screen.getByLabelText('Password'), 'pw')
    await userEvent.click(screen.getByRole('button', { name: 'Sign in' }))
    await userEvent.click(await screen.findByRole('button', { name: 'Start setup' }))
    expect(await screen.findByTestId('totp-secret')).toHaveTextContent('JBSWY3DPEHPK3PXP')
    await userEvent.type(screen.getByLabelText(/6-digit code/), '123456')
    await userEvent.click(screen.getByRole('button', { name: 'Confirm' }))
    expect(await screen.findByText('AAAA-1111')).toBeInTheDocument()
    const cont = screen.getByRole('button', { name: 'Continue' })
    expect(cont).toBeDisabled()
    await userEvent.click(screen.getByLabelText(/I have saved these codes/))
    await waitFor(() => expect(cont).toBeEnabled())
  })
})
