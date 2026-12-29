package com.freshmart.supplier;

import com.freshmart.audit.AuditService;
import com.freshmart.common.ApiException;
import com.freshmart.identity.AdminPrincipal;
import com.freshmart.security.FieldCipher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/** Supplier records. The contact phone is encrypted at rest (field-level AES-GCM bound to the supplier id). */
@Service
public class SupplierService {
    public record SupplierView(UUID id, String name, String contactName, String phone, String notes, boolean active) {}
    private final JdbcClient jdbc;
    private final FieldCipher cipher;
    private final AuditService audit;

    public SupplierService(JdbcClient jdbc, FieldCipher cipher, AuditService audit) { this.jdbc = jdbc; this.cipher = cipher; this.audit = audit; }

    @Transactional
    public UUID create(AdminPrincipal p, String name, String contact, String phone, String notes) {
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("INSERT INTO suppliers(id, store_id, name, contact_name, phone_enc, notes) VALUES (:id,:s,:n,:c,:ph,:no)")
                    .param("id", id).param("s", p.storeId()).param("n", name.trim()).param("c", contact).param("ph", encrypt(id, phone)).param("no", notes).update();
        } catch (DuplicateKeyException e) { throw ApiException.conflict("SUPPLIER_EXISTS", "A supplier with this name already exists"); }
        audit.record(p.userId(), p.email(), "SUPPLIER_CREATED", "supplier", id.toString(), Map.of("name", name.trim()));
        return id;
    }

    @Transactional
    public void update(AdminPrincipal p, UUID id, String name, String contact, String phone, String notes, boolean active) {
        int n;
        try {
            n = jdbc.sql("UPDATE suppliers SET name=:n, contact_name=:c, phone_enc=:ph, notes=:no, active=:a, version=version+1 WHERE id=:id AND store_id=:s")
                    .param("n", name.trim()).param("c", contact).param("ph", encrypt(id, phone)).param("no", notes).param("a", active).param("id", id).param("s", p.storeId()).update();
        } catch (DuplicateKeyException e) { throw ApiException.conflict("SUPPLIER_EXISTS", "A supplier with this name already exists"); }
        if (n == 0) throw ApiException.notFound("Supplier");
        audit.record(p.userId(), p.email(), "SUPPLIER_UPDATED", "supplier", id.toString(), Map.of("active", active));
    }

    @Transactional(readOnly = true)
    public List<SupplierView> list(AdminPrincipal p, int page, int size) {
        int sz = Math.max(1, Math.min(size, 100));
        return jdbc.sql("SELECT id, name, contact_name, phone_enc, notes, active FROM suppliers WHERE store_id=:s ORDER BY lower(name), id LIMIT :l OFFSET :o")
                .param("s", p.storeId()).param("l", sz).param("o", Math.max(0, page) * sz)
                .query((rs, i) -> new SupplierView((UUID) rs.getObject(1), rs.getString(2), rs.getString(3),
                        rs.getString(4) == null ? null : cipher.decrypt(rs.getString(4), "supplier:" + rs.getObject(1)), rs.getString(5), rs.getBoolean(6))).list();
    }

    private String encrypt(UUID id, String phone) {
        if (phone == null || phone.isBlank()) return null;
        if (!phone.matches("^[0-9+ ()-]{6,20}$")) throw ApiException.badRequest("INVALID_PHONE", "Invalid phone number");
        return cipher.encrypt(phone.trim(), "supplier:" + id);
    }
}
