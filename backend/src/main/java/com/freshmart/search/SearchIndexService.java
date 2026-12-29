package com.freshmart.search;

import com.freshmart.catalogue.CatalogueService;
import com.freshmart.catalogue.ProductChanged;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

/** Keeps the derived search index in step with the catalogue, inside the same transaction as the change (BEFORE_COMMIT), so index and catalogue never disagree. */
@Service
public class SearchIndexService {
    private final JdbcClient jdbc;
    private final Embedder embedder;
    private final CatalogueService catalogue;
    private final Clock clock;

    public SearchIndexService(JdbcClient jdbc, Embedder embedder, CatalogueService catalogue, Clock clock) { this.jdbc = jdbc; this.embedder = embedder; this.catalogue = catalogue; this.clock = clock; }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void onProductChanged(ProductChanged e) { index(e.storeId(), e.productId()); }

    @Transactional
    public void index(UUID store, UUID product) {
        String doc = jdbc.sql("""
                SELECT concat_ws(' ', p.name, p.sku,
                       (SELECT string_agg(t.name, ' ') FROM product_translations t WHERE t.product_id = p.id AND t.store_id = p.store_id),
                       (SELECT string_agg(a.alias, ' ') FROM product_aliases a WHERE a.product_id = p.id AND a.store_id = p.store_id),
                       (SELECT c.name FROM categories c WHERE c.id = p.category_id AND c.store_id = p.store_id))
                FROM products p WHERE p.id = :p AND p.store_id = :s""").param("p", product).param("s", store).query(String.class).optional().orElse(null);
        float[] v = doc == null ? null : embedder.embed(doc);
        if (v == null) { jdbc.sql("DELETE FROM product_search_docs WHERE store_id=:s AND product_id=:p").param("s", store).param("p", product).update(); return; }
        jdbc.sql("""
                INSERT INTO product_search_docs(store_id, product_id, embedding, model, updated_at) VALUES (:s,:p,CAST(:v AS vector),:m,:at)
                ON CONFLICT (store_id, product_id) DO UPDATE SET embedding = EXCLUDED.embedding, model = EXCLUDED.model, updated_at = EXCLUDED.updated_at""")
                .param("s", store).param("p", product).param("v", HashingEmbedder.literal(v)).param("m", embedder.modelId()).param("at", Timestamp.from(clock.instant())).update();
    }

    /** Rebuilds the whole index (backfill, or after changing the embedding model). */
    @Transactional
    public int reindexAll(UUID store) {
        List<UUID> ids = catalogue.allProductIds(store);
        for (UUID id : ids) index(store, id);
        return ids.size();
    }
}
