package com.freshmart.search;

import org.springframework.stereotype.Component;

/**
 * Local, deterministic, free, offline embedding: signed feature hashing of word tokens and character 2/3-grams, L2-normalised.
 * It catches typos, spelling variants and partial words in ANY script. It is NOT semantic: it will not know that "thakkali" means tomato.
 * That knowledge comes from aliases (staff-curated, see search misses). A multilingual neural model is a later, approved, optional upgrade.
 */
@Component
public class HashingEmbedder implements Embedder {
    @Override public String modelId() { return "hash-ngram-256-v1"; }

    @Override
    public float[] embed(String text) {
        String norm = SearchText.normalize(text);
        if (norm.isEmpty()) return null;
        float[] v = new float[DIM];
        for (String tok : norm.split(" ")) {
            if (tok.isEmpty()) continue;
            add(v, "w:" + tok, 2f);
            int[] cps = ("^" + tok + "$").codePoints().toArray();
            for (int n = 2; n <= 3; n++)
                for (int i = 0; i + n <= cps.length; i++) add(v, new String(cps, i, n), 1f);
        }
        double sum = 0;
        for (float f : v) sum += f * f;
        if (sum == 0) return null;
        float inv = (float) (1.0 / Math.sqrt(sum));
        for (int i = 0; i < DIM; i++) v[i] *= inv;
        return v;
    }

    private static void add(float[] v, String feature, float w) {
        long h = 0xcbf29ce484222325L;                                   // FNV-1a 64
        for (int i = 0; i < feature.length(); i++) { h ^= feature.charAt(i); h *= 0x100000001b3L; }
        h ^= (h >>> 29); h *= 0xbf58476d1ce4e5b9L; h ^= (h >>> 32);       // avalanche
        v[(int) ((h >>> 1) % DIM)] += ((h & 1) == 0) ? w : -w;
    }

    /** pgvector text literal. */
    public static String literal(float[] v) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < v.length; i++) { if (i > 0) sb.append(','); sb.append(Float.toString(v[i])); }
        return sb.append(']').toString();
    }
}
