package com.freshmart.search;

/** Turns text into a fixed-size unit vector. Swappable: a real multilingual model can replace the local one without touching callers. */
public interface Embedder {
    int DIM = 256;
    String modelId();
    /** @return a unit-length vector of {@link #DIM} values, or null when the text has nothing to embed. */
    float[] embed(String text);
}
