package net.rdlultra.analytics.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Anonymous distribution summaries (roller §4.5, istatistik §7.2): quartiles with linear
 * interpolation, mid-rank percentiles and histograms whose buckets each hold at least
 * {@link #MIN_BUCKET} people. Below k nothing but the suppression flag is returned.
 */
final class Distribution {

    static final int MIN_BUCKET = 5;

    private Distribution() {
    }

    static double quantile(List<Double> sorted, double q) {
        if (sorted.isEmpty()) {
            return Double.NaN;
        }
        double pos = q * (sorted.size() - 1);
        int lo = (int) Math.floor(pos);
        int hi = (int) Math.ceil(pos);
        return sorted.get(lo) + (sorted.get(hi) - sorted.get(lo)) * (pos - lo);
    }

    /** Mid-rank percentile of v in the population (0–100). */
    static double percentile(List<Double> values, double v) {
        long below = values.stream().filter(x -> x < v).count();
        long equal = values.stream().filter(x -> x == v).count();
        return 100.0 * (below + 0.5 * equal) / values.size();
    }

    static Map<String, Object> of(List<Double> values, int k, double min, double max, int buckets) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Double::compareTo);
        if (sorted.size() < k) {
            out.put("suppressed", true);
            out.put("reason", "group_below_k");
            out.put("k", k);
            return out;
        }
        out.put("suppressed", false);
        out.put("n", sorted.size());
        out.put("median", round(quantile(sorted, 0.5)));
        out.put("q1", round(quantile(sorted, 0.25)));
        out.put("q3", round(quantile(sorted, 0.75)));
        double width = (max - min) / buckets;
        List<double[]> raw = new ArrayList<>(); // from, to, count
        for (int i = 0; i < buckets; i++) {
            raw.add(new double[]{min + i * width, min + (i + 1) * width, 0});
        }
        for (double v : sorted) {
            int i = (int) Math.min(buckets - 1, Math.max(0, Math.floor((v - min) / width)));
            raw.get(i)[2]++;
        }
        // merge adjacent buckets until every bucket has at least MIN_BUCKET people
        List<double[]> merged = new ArrayList<>();
        double[] cur = null;
        for (double[] b : raw) {
            if (cur == null) {
                cur = b.clone();
            } else {
                cur[1] = b[1];
                cur[2] += b[2];
            }
            if (cur[2] >= MIN_BUCKET) {
                merged.add(cur);
                cur = null;
            }
        }
        if (cur != null) {
            if (merged.isEmpty()) {
                merged.add(cur);
            } else {
                double[] last = merged.getLast();
                last[1] = cur[1];
                last[2] += cur[2];
            }
        }
        List<Map<String, Object>> hist = new ArrayList<>();
        for (double[] b : merged) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("from", round(b[0]));
            m.put("to", round(b[1]));
            m.put("count", (long) b[2]);
            hist.add(m);
        }
        out.put("histogram", hist);
        return out;
    }

    static double round(double d) {
        return Math.round(d * 100.0) / 100.0;
    }
}
