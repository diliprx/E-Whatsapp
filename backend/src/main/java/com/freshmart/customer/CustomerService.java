package com.freshmart.customer;

import com.freshmart.audit.AuditService;
import com.freshmart.common.ApiException;
import com.freshmart.common.Hashing;
import com.freshmart.common.AppProperties;
import com.freshmart.security.FieldCipher;
import com.freshmart.store.StoreContext;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Customer identity and addresses. Phone, name and address are encrypted at rest (AES-GCM, row-bound AAD);
 * the phone is looked up through an HMAC so plaintext numbers are never stored or indexed.
 * Internal API: the tenant comes from {@link StoreContext}.
 */
@Service
public class CustomerService {
    public record CustomerView(UUID id, String maskedPhone, String language, boolean marketingConsent, String status) {}
    public record Geo(double lat, double lon) {}
    public record Address(UUID id, String label, String address, String pincode, Geo geo) {
        public Address(UUID id, String label, String address, String pincode) { this(id, label, address, pincode, null); }
    }

    private final JdbcClient jdbc;
    private final FieldCipher cipher;
    private final AuditService audit;
    private final byte[] hmacKey;

    public CustomerService(JdbcClient jdbc, FieldCipher cipher, AuditService audit, AppProperties props) {
        this.jdbc = jdbc; this.cipher = cipher; this.audit = audit;
        this.hmacKey = Base64.getDecoder().decode(props.security().hmacKey().trim());
    }

    /** Accepts 10-digit Indian mobiles, optionally prefixed with +91 / 91 / 0. Returns the canonical 10 digits. */
    public static String normalizePhone(String raw) {
        if (raw == null) throw ApiException.badRequest("INVALID_PHONE", "Invalid phone number");
        String d = raw.replaceAll("[\\s()-]", "");
        if (d.startsWith("+")) d = d.substring(1);
        if (d.length() == 12 && d.startsWith("91")) d = d.substring(2);
        else if (d.length() == 11 && d.startsWith("0")) d = d.substring(1);
        if (!d.matches("[6-9][0-9]{9}")) throw ApiException.badRequest("INVALID_PHONE", "Invalid phone number");
        return d;
    }

    private byte[] phoneHash(String phone10) { return Hashing.hmacSha256(hmacKey, "phone:" + phone10); }

    @Transactional
    public UUID findOrCreate(String phone, String name, String language) {
        UUID store = StoreContext.require();
        String p = normalizePhone(phone);
        byte[] h = phoneHash(p);
        Optional<UUID> existing = jdbc.sql("SELECT id FROM customers WHERE store_id=:s AND phone_hash=:h").param("s", store).param("h", h).query(UUID.class).optional();
        if (existing.isPresent()) return existing.get();
        String lang = language == null ? "en" : language;
        if (!Set.of("en", "ta", "ml", "te", "kn", "hi").contains(lang)) throw ApiException.badRequest("UNSUPPORTED_LANGUAGE", "Unsupported language");
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("INSERT INTO customers(id, store_id, phone_hash, phone_enc, name_enc, language) VALUES (:id,:s,:h,:p,:n,:l)")
                    .param("id", id).param("s", store).param("h", h).param("p", cipher.encrypt(p, "customer.phone:" + id))
                    .param("n", name == null || name.isBlank() ? null : cipher.encrypt(clip(name, 100), "customer.name:" + id)).param("l", lang).update();
        } catch (DuplicateKeyException e) {      // concurrent first message from the same number
            return jdbc.sql("SELECT id FROM customers WHERE store_id=:s AND phone_hash=:h").param("s", store).param("h", h).query(UUID.class).single();
        }
        audit.record(null, "system", "CUSTOMER_CREATED", "customer", id.toString(), Map.of());
        return id;
    }

    @Transactional
    public UUID addAddress(UUID customerId, String label, String address, String pincode) {
        UUID store = StoreContext.require();
        requireActive(store, customerId);
        if (address == null || address.isBlank() || address.length() > 400) throw ApiException.badRequest("INVALID_ADDRESS", "Address must be 1-400 characters");
        if (pincode == null || !pincode.matches("[1-9][0-9]{5}")) throw ApiException.badRequest("INVALID_PINCODE", "Invalid pincode");
        Long n = jdbc.sql("SELECT count(*) FROM customer_addresses WHERE store_id=:s AND customer_id=:c AND NOT removed").param("s", store).param("c", customerId).query(Long.class).single();
        if (n >= 10) throw ApiException.conflict("TOO_MANY_ADDRESSES", "At most 10 saved addresses");
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO customer_addresses(id, store_id, customer_id, label, address_enc, pincode) VALUES (:id,:s,:c,:l,:a,:p)")
                .param("id", id).param("s", store).param("c", customerId).param("l", label == null ? null : clip(label, 40))
                .param("a", cipher.encrypt(address.trim(), "customer.address:" + id)).param("p", pincode).update();
        return id;
    }

    /** An address given as a WhatsApp location pin. Coordinates are encrypted like the rest of the address; the caller has already validated them. */
    @Transactional
    public UUID addPinnedAddress(UUID customerId, String label, String addressText, double lat, double lon) {
        UUID store = StoreContext.require();
        requireActive(store, customerId);
        if (addressText == null || addressText.isBlank() || addressText.length() > 400) throw ApiException.badRequest("INVALID_ADDRESS", "Address must be 1-400 characters");
        Long n = jdbc.sql("SELECT count(*) FROM customer_addresses WHERE store_id=:s AND customer_id=:c AND NOT removed").param("s", store).param("c", customerId).query(Long.class).single();
        if (n >= 10) {                                                   // pins are throwaway: drop the oldest instead of refusing the order
            jdbc.sql("UPDATE customer_addresses SET removed=true WHERE id = (SELECT id FROM customer_addresses WHERE store_id=:s AND customer_id=:c AND NOT removed ORDER BY created_at, id LIMIT 1)")
                    .param("s", store).param("c", customerId).update();
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO customer_addresses(id, store_id, customer_id, label, address_enc, pincode, geo_enc) VALUES (:id,:s,:c,:l,:a,NULL,:g)")
                .param("id", id).param("s", store).param("c", customerId).param("l", label == null ? null : clip(label, 40))
                .param("a", cipher.encrypt(addressText.trim(), "customer.address:" + id))
                .param("g", cipher.encrypt(lat + "," + lon, "customer.geo:" + id)).update();
        return id;
    }

    /** Address of THIS customer only; an id belonging to anyone else is "not found". */
    @Transactional(readOnly = true)
    public Address address(UUID customerId, UUID addressId) {
        UUID store = StoreContext.require();
        return jdbc.sql("SELECT id, label, address_enc, pincode, geo_enc FROM customer_addresses WHERE store_id=:s AND customer_id=:c AND id=:id AND NOT removed")
                .param("s", store).param("c", customerId).param("id", addressId)
                .query((rs, i) -> {
                    String g = rs.getString(5);
                    Geo geo = null;
                    if (g != null) { String[] ll = cipher.decrypt(g, "customer.geo:" + rs.getObject(1)).split(","); geo = new Geo(Double.parseDouble(ll[0]), Double.parseDouble(ll[1])); }
                    return new Address((UUID) rs.getObject(1), rs.getString(2), cipher.decrypt(rs.getString(3), "customer.address:" + rs.getObject(1)), rs.getString(4), geo);
                })
                .optional().orElseThrow(() -> ApiException.notFound("Address"));
    }

    @Transactional(readOnly = true)
    public void requireActive(UUID store, UUID customerId) {
        String status = jdbc.sql("SELECT status FROM customers WHERE store_id=:s AND id=:id").param("s", store).param("id", customerId).query(String.class).optional()
                .orElseThrow(() -> ApiException.notFound("Customer"));
        if (!status.equals("ACTIVE")) throw ApiException.forbidden("CUSTOMER_BLOCKED", "Customer is blocked");
    }

    /** Staff view: phone is masked; searching needs the full number (hash lookup), never a partial scan. */
    @Transactional(readOnly = true)
    public List<CustomerView> list(UUID store, String exactPhone, int page, int size) {
        int sz = Math.max(1, Math.min(size, 100));
        String sql = "SELECT id, phone_enc, language, marketing_consent, status FROM customers WHERE store_id=:s"
                + (exactPhone == null ? "" : " AND phone_hash=:h") + " ORDER BY created_at DESC, id LIMIT :l OFFSET :o";
        var spec = jdbc.sql(sql).param("s", store).param("l", sz).param("o", Math.max(0, page) * sz);
        if (exactPhone != null) spec = spec.param("h", phoneHash(normalizePhone(exactPhone)));
        return spec.query((rs, i) -> {
            if (FieldCipher.isErased(rs.getString(2))) return new CustomerView((UUID) rs.getObject(1), "(erased)", rs.getString(3), false, rs.getString(5));
            String phone = cipher.decrypt(rs.getString(2), "customer.phone:" + rs.getObject(1));
            return new CustomerView((UUID) rs.getObject(1), "XXXXXX" + phone.substring(6), rs.getString(3), rs.getBoolean(4), rs.getString(5));
        }).list();
    }

    private static String clip(String s, int max) { String t = s.trim(); return t.length() > max ? t.substring(0, max) : t; }

    /** Customer's WhatsApp id (91 + 10 digits) for the outbound channel only. */
    @Transactional(readOnly = true)
    public String phoneForChannel(UUID customerId) { return "91" + phone(customerId); }

    @Transactional(readOnly = true)
    public String phone(UUID customerId) {
        UUID store = StoreContext.require();
        return jdbc.sql("SELECT phone_enc FROM customers WHERE store_id=:s AND id=:id").param("s", store).param("id", customerId).query(String.class).optional()
                .filter(e -> !FieldCipher.isErased(e)).map(e -> cipher.decrypt(e, "customer.phone:" + customerId)).orElseThrow(() -> ApiException.notFound("Customer"));
    }

    @Transactional(readOnly = true)
    public String language(UUID customerId) {
        return jdbc.sql("SELECT language FROM customers WHERE store_id=:s AND id=:id").param("s", StoreContext.require()).param("id", customerId).query(String.class).optional().orElse("en");
    }

    @Transactional
    public void setLanguage(UUID customerId, String language) {
        if (!Set.of("en", "ta", "ml", "te", "kn", "hi").contains(language)) throw ApiException.badRequest("UNSUPPORTED_LANGUAGE", "Unsupported language");
        jdbc.sql("UPDATE customers SET language=:l WHERE store_id=:s AND id=:id").param("l", language).param("s", StoreContext.require()).param("id", customerId).update();
    }

    /** Withdraws marketing consent (customer sent STOP). Consent is never assumed or re-enabled by the bot. */
    @Transactional
    public void withdrawMarketingConsent(UUID customerId) {
        jdbc.sql("UPDATE customers SET marketing_consent=false WHERE store_id=:s AND id=:id").param("s", StoreContext.require()).param("id", customerId).update();
        audit.record(null, "customer:" + customerId, "MARKETING_CONSENT_WITHDRAWN", "customer", customerId.toString(), Map.of());
    }

    /** The customer themselves sent SUBSCRIBE: an affirmative act, recorded in the audit log. Never set by staff or by default. */
    @Transactional
    public void grantMarketingConsent(UUID customerId) {
        jdbc.sql("UPDATE customers SET marketing_consent=true WHERE store_id=:s AND id=:id").param("s", StoreContext.require()).param("id", customerId).update();
        audit.record(null, "customer:" + customerId, "MARKETING_CONSENT_GRANTED", "customer", customerId.toString(), Map.of("channel", "whatsapp"));
    }

    @Transactional(readOnly = true)
    public Optional<UUID> latestAddressId(UUID customerId) {
        return jdbc.sql("SELECT id FROM customer_addresses WHERE store_id=:s AND customer_id=:c AND NOT removed ORDER BY created_at DESC LIMIT 1")
                .param("s", StoreContext.require()).param("c", customerId).query(UUID.class).optional();
    }
}
