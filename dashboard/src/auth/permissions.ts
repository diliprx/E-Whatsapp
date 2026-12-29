import type { Me } from '../api/types'

/** UI gating only: the server re-checks every request. Hiding a button is a convenience, never a control. */
export const can = (me: Me | null | undefined, permission: string) => !!me && me.permissions.includes(permission)
export const canAny = (me: Me | null | undefined, ...permissions: string[]) => permissions.some((p) => can(me, p))
