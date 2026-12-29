-- V007: MANAGER can change prices, stock and orders, so it is MFA-required like OWNER and FINANCE_STAFF.
UPDATE roles SET mfa_required = true WHERE code = 'MANAGER';
