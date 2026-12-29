package com.freshmart.orders;

import com.freshmart.audit.AuditService;
import com.freshmart.common.ApiException;
import com.freshmart.identity.AdminPrincipal;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/** Delivery fees and minimums are pricing authority: staff-set (PRICE_UPDATE + MFA), never AI- or customer-supplied. */
@Service
public class DeliveryZoneService {
    public record Zone(UUID id, String name, List<String> pincodes, BigDecimal fee, BigDecimal minOrder, BigDecimal freeAbove, boolean active) {}
    private final JdbcClient jdbc;
    private final AuditService audit;

    public DeliveryZoneService(JdbcClient jdbc, AuditService audit) { this.jdbc = jdbc; this.audit = audit; }

    @Transactional
    public UUID create(AdminPrincipal p, String name, List<String> pincodes, BigDecimal fee, BigDecimal minOrder, BigDecimal freeAbove) {
        validate(pincodes, fee, minOrder, freeAbove);
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO delivery_zones(id, store_id, name, pincodes, fee, min_order, free_above) VALUES (:id,:s,:n,CAST(:pc AS text[]),:f,:m,:fa)")
                .param("id", id).param("s", p.storeId()).param("n", name.trim()).param("pc", arr(pincodes)).param("f", money(fee))
                .param("m", money(minOrder == null ? BigDecimal.ZERO : minOrder)).param("fa", freeAbove == null ? null : money(freeAbove)).update();
        audit.record(p.userId(), p.email(), "DELIVERY_ZONE_CREATED", "delivery_zone", id.toString(), Map.of("fee", fee, "pincodes", pincodes.size()));
        return id;
    }

    @Transactional
    public void update(AdminPrincipal p, UUID id, String name, List<String> pincodes, BigDecimal fee, BigDecimal minOrder, BigDecimal freeAbove, boolean active) {
        validate(pincodes, fee, minOrder, freeAbove);
        int n = jdbc.sql("UPDATE delivery_zones SET name=:n, pincodes=CAST(:pc AS text[]), fee=:f, min_order=:m, free_above=:fa, active=:a WHERE id=:id AND store_id=:s")
                .param("n", name.trim()).param("pc", arr(pincodes)).param("f", money(fee)).param("m", money(minOrder == null ? BigDecimal.ZERO : minOrder))
                .param("fa", freeAbove == null ? null : money(freeAbove)).param("a", active).param("id", id).param("s", p.storeId()).update();
        if (n == 0) throw ApiException.notFound("Zone");
        audit.record(p.userId(), p.email(), "DELIVERY_ZONE_UPDATED", "delivery_zone", id.toString(), Map.of("fee", fee, "active", active));
    }

    @Transactional(readOnly = true)
    public List<Zone> list(UUID store) {
        return jdbc.sql("SELECT id, name, pincodes, fee, min_order, free_above, active FROM delivery_zones WHERE store_id=:s ORDER BY name").param("s", store)
                .query((rs, i) -> new Zone((UUID) rs.getObject(1), rs.getString(2), Arrays.asList((String[]) rs.getArray(3).getArray()), rs.getBigDecimal(4), rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getBoolean(7))).list();
    }

    /** The active zone serving a pincode; if two overlap, the cheaper fee wins deterministically. */
    @Transactional(readOnly = true)
    public Optional<Zone> forPincode(UUID store, String pincode) {
        return list(store).stream().filter(z -> z.active() && z.pincodes().contains(pincode)).min(Comparator.comparing(Zone::fee).thenComparing(Zone::id));
    }

    private static void validate(List<String> pincodes, BigDecimal fee, BigDecimal minOrder, BigDecimal freeAbove) {
        if (pincodes == null || pincodes.isEmpty() || pincodes.size() > 200 || pincodes.stream().anyMatch(x -> x == null || !x.matches("[1-9][0-9]{5}")))
            throw ApiException.badRequest("INVALID_PINCODES", "1-200 valid 6-digit pincodes are required");
        if (fee == null || fee.signum() < 0 || fee.compareTo(new BigDecimal("10000")) > 0) throw ApiException.badRequest("INVALID_FEE", "Fee must be between 0 and 10,000");
        if (minOrder != null && minOrder.signum() < 0) throw ApiException.badRequest("INVALID_MINIMUM", "Invalid minimum order");
        if (freeAbove != null && freeAbove.signum() <= 0) throw ApiException.badRequest("INVALID_FREE_ABOVE", "Invalid free-delivery threshold");
        for (BigDecimal b : new BigDecimal[]{fee, minOrder, freeAbove}) if (b != null && b.stripTrailingZeros().scale() > 2) throw ApiException.badRequest("INVALID_PRICE", "At most 2 decimals");
    }

    private static BigDecimal money(BigDecimal v) { return v.setScale(2, RoundingMode.UNNECESSARY); }
    private static String arr(List<String> l) { return "{" + String.join(",", new TreeSet<>(l)) + "}"; }
}
