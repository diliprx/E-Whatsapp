package com.freshmart.search;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.*;

/**
 * Hybrid product search: trigram/exact text match over names, translations and aliases + vector similarity, fused with Reciprocal Rank Fusion.
 * It only RANKS existing active products. It never creates, prices, reserves or sells anything. Callers must treat anything below EXACT as a
 * suggestion the customer has to confirm.
 */
@Service
public class SearchService {
    public enum Confidence { EXACT, LIKELY }
    public record Hit(UUID productId, double score, Confidence confidence, String via) {}

    static final double EXACT_SIM = 0.99, LIKELY_TEXT = 0.45, LIKELY_COSINE = 0.62, LIKELY_FUZZY = 0.60, MIN_TEXT = 0.30;
    private static final int K = 60, CANDIDATES = 20;

    private final JdbcClient jdbc;
    private final Embedder embedder;
    private final Clock clock;

    public SearchService(JdbcClient jdbc, Embedder embedder, Clock clock) { this.jdbc = jdbc; this.embedder = embedder; this.clock = clock; }

    private record Cand(UUID id, double sim) {}

    @Transactional(readOnly = true)
    public List<Hit> search(UUID store, String query, int limit) {
        List<Hit> all = rankAll(store, query);
        return all.subList(0, Math.min(all.size(), Math.max(1, Math.min(limit, 10))));
    }

    /** Every hit, best first (callers normally want {@link #search}). Package-visible for the quality evaluation. */
    @Transactional(readOnly = true)
    List<Hit> rankAll(UUID store, String query) {
        String q = SearchText.normalize(query);
        if (q.length() < 2 || q.length() > 80) return List.of();

        List<Cand> text = jdbc.sql("""
                SELECT id, sim FROM (
                  SELECT p.id, greatest(
                    CASE WHEN lower(p.name) = :q THEN 1.0 ELSE similarity(lower(p.name), :q) END,
                    coalesce((SELECT max(CASE WHEN a.alias_norm = :q THEN 1.0 ELSE similarity(a.alias_norm, :q) END) FROM product_aliases a WHERE a.product_id = p.id AND a.store_id = p.store_id), 0),
                    coalesce((SELECT max(CASE WHEN lower(t.name) = :q THEN 1.0 ELSE similarity(lower(t.name), :q) END) FROM product_translations t WHERE t.product_id = p.id AND t.store_id = p.store_id), 0)
                  )::float8 AS sim
                  FROM products p WHERE p.store_id = :s AND p.active) x
                WHERE sim >= :min ORDER BY sim DESC, id LIMIT :n""")
                .param("q", q).param("s", store).param("min", MIN_TEXT).param("n", CANDIDATES)
                .query((rs, i) -> new Cand((UUID) rs.getObject(1), rs.getDouble(2))).list();

        List<Cand> vec = List.of();
        float[] v = embedder.embed(q);
        if (v != null) {
            vec = jdbc.sql("""
                    SELECT d.product_id, (1 - (d.embedding <=> CAST(:v AS vector)))::float8 FROM product_search_docs d
                    JOIN products p ON p.id = d.product_id AND p.store_id = d.store_id
                    WHERE d.store_id = :s AND p.active ORDER BY d.embedding <=> CAST(:v AS vector), d.product_id LIMIT :n""")
                    .param("v", HashingEmbedder.literal(v)).param("s", store).param("n", CANDIDATES)
                    .query((rs, i) -> new Cand((UUID) rs.getObject(1), rs.getDouble(2))).list();
        }

        // Word-level edit-distance matching (dropped / swapped / wrong letters). Reads the active catalogue's searchable words; fine for thousands of products.
        List<Cand> fuzzy = jdbc.sql("""
                SELECT p.id, concat_ws(' ', lower(p.name),
                       (SELECT string_agg(a.alias_norm, ' ') FROM product_aliases a WHERE a.product_id = p.id AND a.store_id = p.store_id),
                       (SELECT string_agg(lower(t.name), ' ') FROM product_translations t WHERE t.product_id = p.id AND t.store_id = p.store_id))
                FROM products p WHERE p.store_id = :s AND p.active""").param("s", store)
                .query((rs, i) -> new Cand((UUID) rs.getObject(1), EditDistance.fuzzy(q, SearchText.normalize(rs.getString(2))))).list().stream()
                .filter(c -> c.sim() > 0).sorted(Comparator.comparingDouble(Cand::sim).reversed().thenComparing(Cand::id)).limit(CANDIDATES).toList();

        Map<UUID, double[]> fused = new LinkedHashMap<>();           // [rrf, textSim, cosine, fuzzy]
        for (int i = 0; i < text.size(); i++) { var f = fused.computeIfAbsent(text.get(i).id(), k -> new double[4]); f[0] += 1.0 / (K + i + 1); f[1] = text.get(i).sim(); }
        for (int i = 0; i < vec.size(); i++) { var f = fused.computeIfAbsent(vec.get(i).id(), k -> new double[4]); f[0] += 1.0 / (K + i + 1); f[2] = vec.get(i).sim(); }

        for (int i = 0; i < fuzzy.size(); i++) { var f = fused.computeIfAbsent(fuzzy.get(i).id(), k -> new double[4]); f[0] += 1.0 / (K + i + 1); f[3] = fuzzy.get(i).sim(); }

        List<Hit> hits = new ArrayList<>();
        for (var e : fused.entrySet()) {
            double[] f = e.getValue();
            Confidence c = f[1] >= EXACT_SIM ? Confidence.EXACT : (f[1] >= LIKELY_TEXT || f[2] >= LIKELY_COSINE || f[3] >= LIKELY_FUZZY) ? Confidence.LIKELY : null;
            if (c == null) continue;                                  // weak matches are not offered at all
            hits.add(new Hit(e.getKey(), f[0] + (c == Confidence.EXACT ? 1.0 : 0), c, f[1] > 0 && f[2] > 0 ? "text+vector" : f[1] > 0 ? "text" : f[3] > 0 ? "edit-distance" : "vector"));
        }
        hits.sort(Comparator.comparingDouble(Hit::score).reversed().thenComparing(Hit::productId));
        return hits;
    }

    // ------------------------------------------------------------------ misses
    public record Miss(UUID id, String query, int hits, java.time.Instant lastSeen, boolean resolved) {}

    /** Remembers a query nothing matched, so staff can add an alias. Queries that look like personal data are never stored. */
    @Transactional
    public void recordMiss(UUID store, String query) {
        String q = SearchText.normalize(query);
        if (q.length() < 2 || q.length() > 80 || q.replaceAll("[^0-9]", "").length() >= 6 || query.contains("@")) return;
        jdbc.sql("""
                INSERT INTO search_misses(id, store_id, query_norm, first_seen, last_seen) VALUES (:id,:s,:q,:at,:at)
                ON CONFLICT (store_id, query_norm) DO UPDATE SET hits = search_misses.hits + 1, last_seen = EXCLUDED.last_seen, resolved = false""")
                .param("id", UUID.randomUUID()).param("s", store).param("q", q).param("at", Timestamp.from(clock.instant())).update();
    }

    @Transactional(readOnly = true)
    public List<Miss> misses(UUID store, boolean includeResolved, int limit) {
        return jdbc.sql("SELECT id, query_norm, hits, last_seen, resolved FROM search_misses WHERE store_id=:s AND (:all OR NOT resolved) ORDER BY hits DESC, last_seen DESC, id LIMIT :l")
                .param("s", store).param("all", includeResolved).param("l", Math.max(1, Math.min(limit, 200)))
                .query((rs, i) -> new Miss((UUID) rs.getObject(1), rs.getString(2), rs.getInt(3), rs.getTimestamp(4).toInstant(), rs.getBoolean(5))).list();
    }

    @Transactional
    public boolean resolveMiss(UUID store, UUID id, UUID by) {
        return jdbc.sql("UPDATE search_misses SET resolved=true, resolved_by=:u WHERE store_id=:s AND id=:id").param("u", by).param("s", store).param("id", id).update() > 0;
    }
}
