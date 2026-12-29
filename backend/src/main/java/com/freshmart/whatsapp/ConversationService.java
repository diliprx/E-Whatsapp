package com.freshmart.whatsapp;

import com.freshmart.common.ApiException;
import com.freshmart.security.FieldCipher;
import com.freshmart.store.StoreContext;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/** The chat channel's own service: owns ONLY the whatsapp_* tables (domain data is reached through the domain services). Message text is encrypted per row (AAD binds ciphertext to its row). */
@Service
public class ConversationService {
    public record Conv(UUID id, UUID customerId, String state, Map<String, Object> ctx, String handover, UUID assignedTo, int unknownCount, Instant lastInboundAt) {}
    public record MessageView(UUID id, String direction, String type, String text, String status, UUID sentBy, Instant createdAt) {}
    public record ConvSummary(UUID id, UUID customerId, String handover, UUID assignedTo, Instant lastInboundAt, String state) {}
    public record Due(UUID id, UUID conversationId, UUID customerId, String text, int attempts) {}

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
    private final JdbcClient jdbc;
    private final FieldCipher cipher;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    public ConversationService(JdbcClient jdbc, FieldCipher cipher, Clock clock) { this.jdbc = jdbc; this.cipher = cipher; this.clock = clock; }

    private static String aad(UUID id) { return "wa.msg:" + id; }
    private static Timestamp ts(Instant i) { return i == null ? null : Timestamp.from(i); }

    /** Finds or creates the customer's conversation and locks it, so messages from one customer are processed one at a time. */
    @Transactional
    public Conv lockConversation(UUID customerId) {
        UUID store = StoreContext.require();
        jdbc.sql("INSERT INTO whatsapp_conversations(id, store_id, customer_id) VALUES (:id,:s,:c) ON CONFLICT (store_id, customer_id) DO NOTHING")
                .param("id", UUID.randomUUID()).param("s", store).param("c", customerId).update();
        return jdbc.sql("SELECT id, customer_id, state, context::text, handover, assigned_to, unknown_count, last_inbound_at FROM whatsapp_conversations WHERE store_id=:s AND customer_id=:c FOR UPDATE")
                .param("s", store).param("c", customerId).query((rs, i) -> new Conv((UUID) rs.getObject(1), (UUID) rs.getObject(2), rs.getString(3), parse(rs.getString(4)), rs.getString(5),
                        (UUID) rs.getObject(6), rs.getInt(7), rs.getTimestamp(8) == null ? null : rs.getTimestamp(8).toInstant())).single();
    }

    private Map<String, Object> parse(String s) { try { return json.readValue(s, MAP); } catch (Exception e) { return new HashMap<>(); } }

    @Transactional
    public void save(Conv c, String state, Map<String, Object> ctx, String handover, UUID assignedTo, int unknownCount) {
        jdbc.sql("UPDATE whatsapp_conversations SET state=:st, context=CAST(:ctx AS jsonb), handover=:h, assigned_to=:a, unknown_count=:u, version=version+1 WHERE store_id=:s AND id=:id")
                .param("st", state).param("ctx", json.writeValueAsString(ctx)).param("h", handover).param("a", assignedTo).param("u", unknownCount)
                .param("s", StoreContext.require()).param("id", c.id()).update();
    }

    /** @return false if this WhatsApp message id was already stored (webhook retry / replay). */
    @Transactional
    public boolean insertInbound(UUID convId, String wamid, String type, String text) {
        UUID id = UUID.randomUUID();
        int n = jdbc.sql("""
                INSERT INTO whatsapp_messages(id, store_id, conversation_id, direction, wamid, msg_type, body_enc, status, created_at)
                VALUES (:id,:s,:c,'IN',:w,:t,:b,'RECEIVED',:at) ON CONFLICT (store_id, wamid) WHERE wamid IS NOT NULL DO NOTHING""")
                .param("id", id).param("s", StoreContext.require()).param("c", convId).param("w", wamid).param("t", type)
                .param("b", text == null ? null : cipher.encrypt(text, aad(id))).param("at", ts(clock.instant())).update();
        if (n == 0) return false;
        jdbc.sql("UPDATE whatsapp_conversations SET last_inbound_at=:at WHERE store_id=:s AND id=:c").param("at", ts(clock.instant())).param("s", StoreContext.require()).param("c", convId).update();
        return true;
    }

    @Transactional
    public UUID enqueue(UUID convId, String text, UUID sentBy) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO whatsapp_messages(id, store_id, conversation_id, direction, msg_type, body_enc, status, sent_by, next_attempt_at, created_at)
                VALUES (:id,:s,:c,'OUT','text',:b,'QUEUED',:u,:at,:at)""")
                .param("id", id).param("s", StoreContext.require()).param("c", convId).param("b", cipher.encrypt(text, aad(id))).param("u", sentBy).param("at", ts(clock.instant())).update();
        return id;
    }

    /** Claims due messages (lease: next attempt in 2 minutes) so a crash mid-send leads to a retry rather than a lost message. */
    @Transactional
    public List<Due> claimDue(int limit) {
        UUID store = StoreContext.require();
        Instant now = clock.instant();
        var rows = jdbc.sql("""
                SELECT m.id, m.conversation_id, c.customer_id, m.body_enc, m.attempts FROM whatsapp_messages m
                JOIN whatsapp_conversations c ON c.id = m.conversation_id AND c.store_id = m.store_id
                WHERE m.store_id=:s AND m.status='QUEUED' AND m.next_attempt_at <= :now ORDER BY m.next_attempt_at, m.seq LIMIT :l FOR UPDATE OF m SKIP LOCKED""")
                .param("s", store).param("now", ts(now)).param("l", limit)
                .query((rs, i) -> new Object[]{rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getString(4), rs.getInt(5)}).list();
        List<Due> out = new ArrayList<>();
        for (Object[] r : rows) {
            jdbc.sql("UPDATE whatsapp_messages SET attempts = attempts + 1, next_attempt_at=:n WHERE store_id=:s AND id=:id")
                    .param("n", ts(now.plus(Duration.ofMinutes(2)))).param("s", store).param("id", r[0]).update();
            out.add(new Due((UUID) r[0], (UUID) r[1], (UUID) r[2], cipher.decrypt((String) r[3], aad((UUID) r[0])), (Integer) r[4] + 1));
        }
        return out;
    }

    @Transactional
    public void markSent(UUID id, String wamid) {
        jdbc.sql("UPDATE whatsapp_messages SET status='SENT', wamid=:w, next_attempt_at=NULL, error=NULL WHERE store_id=:s AND id=:id AND status='QUEUED'")
                .param("w", wamid).param("s", StoreContext.require()).param("id", id).update();
    }

    @Transactional
    public void markRetry(UUID id, Instant next, String error) {
        jdbc.sql("UPDATE whatsapp_messages SET next_attempt_at=:n, error=:e WHERE store_id=:s AND id=:id AND status='QUEUED'")
                .param("n", ts(next)).param("e", clip(error)).param("s", StoreContext.require()).param("id", id).update();
    }

    @Transactional
    public void markFailed(UUID id, String error) {
        jdbc.sql("UPDATE whatsapp_messages SET status='FAILED', next_attempt_at=NULL, error=:e WHERE store_id=:s AND id=:id AND status='QUEUED'")
                .param("e", clip(error)).param("s", StoreContext.require()).param("id", id).update();
    }

    private static String clip(String s) { return s == null ? null : s.substring(0, Math.min(s.length(), 200)); }

    /** Delivery receipts only move a message forward (SENT -> DELIVERED -> READ); FAILED is accepted from any non-final state. */
    @Transactional
    public void applyStatus(String wamid, String status) {
        if (!Set.of("SENT", "DELIVERED", "READ", "FAILED").contains(status)) return;
        jdbc.sql("""
                UPDATE whatsapp_messages SET status=:st WHERE store_id=:s AND wamid=:w AND direction='OUT'
                  AND (CASE status WHEN 'QUEUED' THEN 0 WHEN 'SENT' THEN 1 WHEN 'DELIVERED' THEN 2 WHEN 'READ' THEN 3 ELSE 4 END)
                    < (CASE :st WHEN 'SENT' THEN 1 WHEN 'DELIVERED' THEN 2 WHEN 'READ' THEN 3 ELSE 4 END)""")
                .param("st", status).param("s", StoreContext.require()).param("w", wamid).update();
    }

    @Transactional(readOnly = true)
    public Instant lastInbound(UUID convId) {
        var t = jdbc.sql("SELECT last_inbound_at FROM whatsapp_conversations WHERE store_id=:s AND id=:id").param("s", StoreContext.require()).param("id", convId).query(Timestamp.class).optional();
        return t.map(Timestamp::toInstant).orElse(null);
    }

    @Transactional(readOnly = true)
    public Optional<UUID> conversationOfCustomer(UUID customerId) {
        return jdbc.sql("SELECT id FROM whatsapp_conversations WHERE store_id=:s AND customer_id=:c").param("s", StoreContext.require()).param("c", customerId).query(UUID.class).optional();
    }

    @Transactional(readOnly = true)
    public Optional<ConvSummary> find(UUID id) {
        return jdbc.sql("SELECT id, customer_id, handover, assigned_to, last_inbound_at, state FROM whatsapp_conversations WHERE store_id=:s AND id=:id")
                .param("s", StoreContext.require()).param("id", id)
                .query((rs, i) -> new ConvSummary((UUID) rs.getObject(1), (UUID) rs.getObject(2), rs.getString(3), (UUID) rs.getObject(4),
                        rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toInstant(), rs.getString(6))).optional();
    }

    @Transactional(readOnly = true)
    public List<ConvSummary> list(String handover, int page, int size) {
        int sz = Math.max(1, Math.min(size, 100));
        return jdbc.sql("""
                SELECT id, customer_id, handover, assigned_to, last_inbound_at, state FROM whatsapp_conversations
                WHERE store_id=:s AND (CAST(:h AS text) IS NULL OR handover=:h) ORDER BY last_inbound_at DESC NULLS LAST, id LIMIT :l OFFSET :o""")
                .param("s", StoreContext.require()).param("h", handover).param("l", sz).param("o", Math.max(0, page) * sz)
                .query((rs, i) -> new ConvSummary((UUID) rs.getObject(1), (UUID) rs.getObject(2), rs.getString(3), (UUID) rs.getObject(4),
                        rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toInstant(), rs.getString(6))).list();
    }

    @Transactional(readOnly = true)
    public List<MessageView> messages(UUID convId, int limit) {
        var rows = jdbc.sql("SELECT id, direction, msg_type, body_enc, status, sent_by, created_at FROM whatsapp_messages WHERE store_id=:s AND conversation_id=:c ORDER BY seq DESC LIMIT :l")
                .param("s", StoreContext.require()).param("c", convId).param("l", Math.max(1, Math.min(limit, 200)))
                .query((rs, i) -> new MessageView((UUID) rs.getObject(1), rs.getString(2), rs.getString(3), rs.getString(4) == null ? null : FieldCipher.isErased(rs.getString(4)) ? "(removed)" : Interactive.bodyOf(cipher.decrypt(rs.getString(4), aad((UUID) rs.getObject(1)))),
                        rs.getString(5), (UUID) rs.getObject(6), rs.getTimestamp(7).toInstant())).list();
        List<MessageView> out = new ArrayList<>(rows);
        Collections.reverse(out);
        return out;
    }

    @Transactional
    public void setHandover(UUID convId, String handover, UUID assignedTo) {
        int n = jdbc.sql("UPDATE whatsapp_conversations SET handover=:h, assigned_to=:a, unknown_count=0, state='IDLE', context='{}'::jsonb WHERE store_id=:s AND id=:id")
                .param("h", handover).param("a", assignedTo).param("s", StoreContext.require()).param("id", convId).update();
        if (n == 0) throw ApiException.notFound("Conversation");
    }
}
