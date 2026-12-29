package com.freshmart.identity;

/** Session lifecycle. Only ACTIVE sessions carry role/permission authorities; pending ones can only complete their next step. */
public enum SessionState {
    PENDING_PASSWORD_CHANGE, PENDING_MFA_ENROLL, PENDING_MFA_VERIFY, ACTIVE
}
