package org.marinelens;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class RankingTest {
  Map<String, Object> row(String id, Double accuracy, Double latency) {
    var m = new LinkedHashMap<String, Object>();
    m.put("map50", accuracy);
    m.put("latency_ms", latency);
    return Map.of("model_id", id, "metrics", m);
  }

  List<Map<String, Object>> items(Map<String, Object> r) {
    return (List<Map<String, Object>>) r.get("items");
  }

  @Test
  void directionAndNormalizedWeights() {
    var r =
        Ranking.calculate(
            List.of(row("a", .8, 20.), row("b", .6, 10.)),
            Map.of("map50", 3., "latency_ms", 1.),
            null);
    assertEquals("a", items(r).get(0).get("model_id"));
    assertEquals(75., items(r).get(0).get("score"));
    assertEquals(.75, ((Map<?, ?>) r.get("weights")).get("map50"));
  }

  @Test
  void latencyAscending() {
    var r =
        Ranking.calculate(
            List.of(row("a", .8, 20.), row("b", .6, 10.)), Map.of("latency_ms", 1.), null);
    assertEquals("b", items(r).get(0).get("model_id"));
  }

  @Test
  void constantAndStableTies() {
    var r =
        Ranking.calculate(List.of(row("b", .8, 20.), row("a", .8, 20.)), Map.of("map50", 1.), null);
    assertEquals(100., items(r).get(0).get("score"));
    assertEquals(1, items(r).get(1).get("rank"));
    assertEquals("a", items(r).get(0).get("model_id"));
  }

  @Test
  void missingExcludedAndCompleteCohortBounds() {
    var cohort = List.of(row("a", .8, 20.), row("b", .6, 10.), row("c", null, 30.));
    var full = Ranking.calculate(cohort, Map.of("map50", 1., "latency_ms", 1.), null);
    assertEquals(1, ((List<?>) full.get("excluded")).size());
    var filtered = Ranking.calculate(cohort, Map.of("map50", 1., "latency_ms", 1.), Set.of("a"));
    assertEquals(full.get("bounds"), filtered.get("bounds"));
    assertEquals(
        items(full).stream()
            .filter(r -> r.get("model_id").equals("a"))
            .findFirst()
            .orElseThrow()
            .get("score"),
        items(filtered).get(0).get("score"));
  }

  @Test
  void rejectsInvalidWeights() {
    assertThrows(ApiError.class, () -> Ranking.calculate(List.of(), Map.of("map50", 0.), null));
    assertThrows(ApiError.class, () -> Ranking.calculate(List.of(), Map.of("map50", -1.), null));
    assertThrows(
        ApiError.class, () -> Ranking.calculate(List.of(), Map.of("map50", Double.NaN), null));
    assertThrows(ApiError.class, () -> Ranking.calculate(List.of(), Map.of("unknown", 1.), null));
  }

  @Test
  void fullPrecisionNotRoundedTie() {
    var r =
        Ranking.calculate(
            List.of(row("a", .800000001, 20.), row("b", .8, 20.)), Map.of("map50", 1.), null);
    assertEquals(2, items(r).get(1).get("rank"));
  }

  @Test
  void classAp() {
    var a =
        Map.<String, Object>of("model_id", "a", "metrics", Map.of("per_class_ap", Map.of("4", .9)));
    var b =
        Map.<String, Object>of("model_id", "b", "metrics", Map.of("per_class_ap", Map.of("4", .4)));
    var r = Ranking.calculate(List.of(a, b), Map.of("ap_4", 1.), null);
    assertEquals("a", items(r).get(0).get("model_id"));
  }
}
