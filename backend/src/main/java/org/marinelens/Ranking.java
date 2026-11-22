package org.marinelens;

import static org.marinelens.Support.*;

import java.util.*;

/** Pure ranking: bounds always come from the immutable full cohort. */
final class Ranking {
  static final Set<String> METRICS =
      Set.of("map50", "map50_95", "precision", "recall", "latency_ms");

  static boolean validKey(String key) {
    return METRICS.contains(key) || key.matches("ap_[0-9]");
  }

  static Double metric(Map<String, Object> row, String key) {
    var m = (Map<String, Object>) row.get("metrics");
    Object value;
    if (key.startsWith("ap_")) {
      var ap = (Map<String, Object>) m.get("per_class_ap");
      value = ap == null ? null : ap.get(key.substring(3));
    } else value = m.get(key);
    return value instanceof Number && Double.isFinite(number(value)) ? number(value) : null;
  }

  static Map<String, Object> calculate(
      List<Map<String, Object>> cohort, Map<String, Double> weights, Set<String> visible) {
    require(!weights.isEmpty(), 400, "至少选择一个指标");
    double sum = 0;
    for (var e : weights.entrySet()) {
      require(
          validKey(e.getKey()) && Double.isFinite(e.getValue()) && e.getValue() >= 0,
          400,
          "指标或权重无效");
      sum += e.getValue();
    }
    require(sum > 0 && Double.isFinite(sum), 400, "至少有一个正权重");
    var normalized = new LinkedHashMap<String, Double>();
    for (var e : weights.entrySet())
      if (e.getValue() > 0) normalized.put(e.getKey(), e.getValue() / sum);
    var bounds = new LinkedHashMap<String, Object>();
    for (String key : normalized.keySet()) {
      var values = cohort.stream().map(r -> metric(r, key)).filter(Objects::nonNull).toList();
      var b = new LinkedHashMap<String, Object>();
      b.put("min", values.stream().min(Double::compare).orElse(null));
      b.put("max", values.stream().max(Double::compare).orElse(null));
      b.put("direction", key.equals("latency_ms") ? "lower" : "higher");
      bounds.put(key, b);
    }
    var eligible = new ArrayList<Map<String, Object>>();
    var excluded = new ArrayList<Map<String, Object>>();
    for (var row : cohort) {
      double score = 0;
      var missing = new ArrayList<String>();
      var parts = new LinkedHashMap<String, Double>();
      for (var e : normalized.entrySet()) {
        Double value = metric(row, e.getKey());
        if (value == null) {
          missing.add(e.getKey());
          continue;
        }
        var b = (Map<String, Object>) bounds.get(e.getKey());
        double min = number(b.get("min")), max = number(b.get("max"));
        double n =
            max == min
                ? 1
                : (e.getKey().equals("latency_ms")
                    ? (max - value) / (max - min)
                    : (value - min) / (max - min));
        parts.put(e.getKey(), n);
        score += n * e.getValue();
      }
      var result = new LinkedHashMap<>(row);
      if (!missing.isEmpty()) {
        result.put("missing", missing);
        excluded.add(result);
      } else {
        result.put("score", 100 * score);
        result.put("normalized", parts);
        eligible.add(result);
      }
    }
    eligible.sort(
        Comparator.<Map<String, Object>>comparingDouble(r -> -number(r.get("score")))
            .thenComparing(r -> r.get("model_id").toString()));
    double previous = Double.NaN;
    int rank = 0;
    for (int i = 0; i < eligible.size(); i++) {
      double score = number(eligible.get(i).get("score"));
      if (Double.compare(score, previous) != 0) rank = i + 1;
      eligible.get(i).put("rank", rank);
      previous = score;
    }
    if (visible != null && !visible.isEmpty()) {
      eligible.removeIf(r -> !visible.contains(r.get("model_id").toString()));
      excluded.removeIf(r -> !visible.contains(r.get("model_id").toString()));
    }
    return Map.of(
        "items",
        eligible,
        "excluded",
        excluded,
        "weights",
        normalized,
        "bounds",
        bounds,
        "cohort_size",
        cohort.size(),
        "explanation",
        "参照完整榜单版本；得分为所选权重下的相对分。mAP 包含各类别 AP，额外选择某类 AP 会进一步强调该类。并列使用完整计算精度。");
  }
}
