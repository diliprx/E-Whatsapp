package com.freshmart.search;

/** Optimal-string-alignment distance (insert, delete, substitute, swap adjacent letters), on code points so Indic scripts work. */
public final class EditDistance {
    private EditDistance() {}

    public static int osa(String a, String b) {
        int[] x = a.codePoints().toArray(), y = b.codePoints().toArray();
        int[][] d = new int[x.length + 1][y.length + 1];
        for (int i = 0; i <= x.length; i++) d[i][0] = i;
        for (int j = 0; j <= y.length; j++) d[0][j] = j;
        for (int i = 1; i <= x.length; i++)
            for (int j = 1; j <= y.length; j++) {
                int cost = x[i - 1] == y[j - 1] ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && x[i - 1] == y[j - 2] && x[i - 2] == y[j - 1]) d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
            }
        return d[x.length][y.length];
    }

    /**
     * Word-level fuzzy similarity of a query to a document (all words normalised): every query word must match some document word within a
     * length-dependent tolerance (words under 4 letters must match exactly; 4-5 letters allow 1 edit; 6+ allow 2). Returns the mean per-word similarity, or 0.
     */
    public static double fuzzy(String query, String doc) {
        String[] q = query.split(" "), d = doc.split(" ");
        double sum = 0;
        for (String w : q) {
            int len = w.codePointCount(0, w.length());
            int tol = len < 4 ? 0 : len < 6 ? 1 : 2;
            double best = 0;
            for (String v : d) {
                int vl = v.codePointCount(0, v.length());
                if (Math.abs(vl - len) > tol) continue;
                int dist = osa(w, v);
                if (dist <= tol) best = Math.max(best, 1.0 - dist / (double) Math.max(len, vl));
            }
            if (best == 0) return 0;
            sum += best;
        }
        return sum / q.length;
    }
}
