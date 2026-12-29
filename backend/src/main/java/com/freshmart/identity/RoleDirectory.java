package com.freshmart.identity;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.*;

/** Read access to the role/permission reference data and a user's grants. */
@Repository
public class RoleDirectory {
    public record Grants(Set<String> roles, Set<String> permissions, boolean mfaRequired) {}

    private final JdbcClient jdbc;

    public RoleDirectory(JdbcClient jdbc) { this.jdbc = jdbc; }

    public Grants grantsOf(UUID storeId, UUID userId) {
        List<Map<String, Object>> rows = jdbc.sql("""
                SELECT r.code AS role, r.mfa_required AS mfa, rp.permission_code AS perm
                FROM user_roles ur JOIN roles r ON r.id = ur.role_id
                LEFT JOIN role_permissions rp ON rp.role_id = r.id
                WHERE ur.store_id = :store AND ur.user_id = :user
                """).param("store", storeId).param("user", userId).query().listOfRows();
        Set<String> roles = new TreeSet<>(), perms = new TreeSet<>();
        boolean mfa = false;
        for (Map<String, Object> r : rows) {
            roles.add((String) r.get("role"));
            if (r.get("perm") != null) perms.add((String) r.get("perm"));
            mfa |= Boolean.TRUE.equals(r.get("mfa"));
        }
        return new Grants(roles, perms, mfa);
    }

    public Map<String, UUID> roleIds() {
        Map<String, UUID> m = new HashMap<>();
        jdbc.sql("SELECT id, code FROM roles").query((rs, n) -> {
            m.put(rs.getString("code"), (UUID) rs.getObject("id"));
            return null;
        }).list();
        return m;
    }

    public List<String> roleCodesOf(UUID storeId, UUID userId) {
        return jdbc.sql("SELECT r.code FROM user_roles ur JOIN roles r ON r.id = ur.role_id " +
                        "WHERE ur.store_id = :s AND ur.user_id = :u ORDER BY r.code")
                .param("s", storeId).param("u", userId).query(String.class).list();
    }

    public void replaceRoles(UUID storeId, UUID userId, Collection<UUID> roleIds, UUID grantedBy) {
        jdbc.sql("DELETE FROM user_roles WHERE store_id = :s AND user_id = :u").param("s", storeId).param("u", userId).update();
        for (UUID rid : roleIds) {
            jdbc.sql("INSERT INTO user_roles(store_id, user_id, role_id, granted_by) VALUES (:s,:u,:r,:g)")
                    .param("s", storeId).param("u", userId).param("r", rid).param("g", grantedBy).update();
        }
    }

    public long activeOwnerCount(UUID storeId) {
        return jdbc.sql("""
                SELECT count(*) FROM users u JOIN user_roles ur ON ur.user_id = u.id AND ur.store_id = u.store_id
                JOIN roles r ON r.id = ur.role_id
                WHERE u.store_id = :s AND u.status = 'ACTIVE' AND r.code = 'OWNER'
                """).param("s", storeId).query(Long.class).single();
    }
}
