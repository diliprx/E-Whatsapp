-- V005: roles, permissions and the role->permission matrix. Changing authorization = new migration + review.
-- Design notes:
--  * PAYMENT_VERIFY is held ONLY by OWNER and FINANCE_STAFF (both MFA-required). Nothing else can mark a payment verified.
--  * REFUND_APPROVE is OWNER only (separation of duties from FINANCE_STAFF who verifies payments).
--  * MFA is required for OWNER and FINANCE_STAFF; enforced by the app from roles.mfa_required.

INSERT INTO permissions(code, description) VALUES
 ('USER_VIEW','View staff accounts'),('USER_MANAGE','Create/disable staff, assign roles, reset MFA/password'),
 ('AUDIT_VIEW','View audit log'),('SECURITY_EVENT_VIEW','View security events'),
 ('SETTINGS_MANAGE','Change system settings'),('ACTUATOR_VIEW','View operational metrics'),
 ('COMPLIANCE_VIEW','View compliance register'),
 ('PRODUCT_VIEW','View catalogue'),('PRODUCT_MANAGE','Create/edit products'),('PRICE_UPDATE','Change selling prices'),
 ('INVENTORY_VIEW','View stock'),('INVENTORY_ADJUST','Adjust stock / record spoilage'),('SUPPLIER_MANAGE','Manage suppliers and purchases'),
 ('ORDER_VIEW','View orders'),('ORDER_MANAGE','Prepare/update orders'),('ORDER_ASSIGN_DELIVERY','Assign deliveries'),
 ('DELIVERY_VIEW_ASSIGNED','View own assigned deliveries only'),('DELIVERY_UPDATE_ASSIGNED','Update own assigned deliveries only'),
 ('CUSTOMER_VIEW','View customers'),('CUSTOMER_SUPPORT_HANDLE','Handle customer conversations'),('CUSTOMER_DATA_EXPORT','Export customer data'),
 ('COUPON_MANAGE','Manage coupons and loyalty'),
 ('FINANCE_VIEW','View financial dashboards'),('EXPENSE_RECORD','Record expenses'),('EXPENSE_CORRECT','Correct expenses via adjustment'),
 ('PAYMENT_VIEW','View payments'),('PAYMENT_VERIFY','Verify a customer payment against bank/UPI records'),
 ('REFUND_APPROVE','Approve refunds'),('RECONCILIATION_MANAGE','Perform cash/bank reconciliation'),
 ('REPORT_VIEW','View reports'),('REPORT_EXPORT','Export reports as CSV');

INSERT INTO roles(code, description, mfa_required) VALUES
 ('OWNER','Shop owner',true),('MANAGER','Shop manager',false),('INVENTORY_STAFF','Inventory staff',false),
 ('ORDER_STAFF','Order preparation staff',false),('DELIVERY_STAFF','Delivery staff',false),
 ('FINANCE_STAFF','Finance / accounts staff',true),('CUSTOMER_SUPPORT','Customer support',false);

INSERT INTO role_permissions(role_id, permission_code)
SELECT r.id, p.code FROM roles r, permissions p WHERE r.code = 'OWNER';

INSERT INTO role_permissions(role_id, permission_code)
SELECT r.id, x.p FROM roles r JOIN (VALUES
 ('MANAGER','USER_VIEW'),('MANAGER','PRODUCT_VIEW'),('MANAGER','PRODUCT_MANAGE'),('MANAGER','PRICE_UPDATE'),
 ('MANAGER','INVENTORY_VIEW'),('MANAGER','INVENTORY_ADJUST'),('MANAGER','SUPPLIER_MANAGE'),
 ('MANAGER','ORDER_VIEW'),('MANAGER','ORDER_MANAGE'),('MANAGER','ORDER_ASSIGN_DELIVERY'),
 ('MANAGER','CUSTOMER_VIEW'),('MANAGER','COUPON_MANAGE'),('MANAGER','REPORT_VIEW'),('MANAGER','COMPLIANCE_VIEW'),
 ('INVENTORY_STAFF','PRODUCT_VIEW'),('INVENTORY_STAFF','INVENTORY_VIEW'),('INVENTORY_STAFF','INVENTORY_ADJUST'),
 ('ORDER_STAFF','PRODUCT_VIEW'),('ORDER_STAFF','ORDER_VIEW'),('ORDER_STAFF','ORDER_MANAGE'),
 ('DELIVERY_STAFF','DELIVERY_VIEW_ASSIGNED'),('DELIVERY_STAFF','DELIVERY_UPDATE_ASSIGNED'),
 ('FINANCE_STAFF','ORDER_VIEW'),('FINANCE_STAFF','FINANCE_VIEW'),('FINANCE_STAFF','EXPENSE_RECORD'),
 ('FINANCE_STAFF','EXPENSE_CORRECT'),('FINANCE_STAFF','PAYMENT_VIEW'),('FINANCE_STAFF','PAYMENT_VERIFY'),
 ('FINANCE_STAFF','RECONCILIATION_MANAGE'),('FINANCE_STAFF','REPORT_VIEW'),('FINANCE_STAFF','REPORT_EXPORT'),
 ('CUSTOMER_SUPPORT','CUSTOMER_VIEW'),('CUSTOMER_SUPPORT','CUSTOMER_SUPPORT_HANDLE'),('CUSTOMER_SUPPORT','ORDER_VIEW')
) AS x(role_code, p) ON x.role_code = r.code;
