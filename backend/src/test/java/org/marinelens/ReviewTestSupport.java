package org.marinelens;

import java.nio.file.Files;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.*;

/** In-memory doubles; these tests never connect to the local demo database. */
final class ReviewTestSupport {
  static class ImmediateTx extends TransactionTemplate {
    @Override
    public <T> T execute(TransactionCallback<T> action) {
      return action.doInTransaction(new SimpleTransactionStatus());
    }
  }

  static class Db extends JdbcTemplate {
    final List<List<Object>> writes = new ArrayList<>();
    boolean failInsert, conflictingVersion;
    Map<String, Object> storedWeight;

    @Override
    public List<Map<String, Object>> queryForList(String sql, Object... args) {
      if (sql.startsWith("SELECT id,adapter FROM models"))
        return List.of(Map.of("id", "custom", "adapter", "YOLO"));
      if (sql.startsWith("SELECT id FROM models")) return List.of(Map.of("id", "custom"));
      if (sql.startsWith("SELECT w.*,m.adapter"))
        return storedWeight == null ? List.of() : List.of(storedWeight);
      if (sql.startsWith("SELECT id,sha256 FROM weights") && conflictingVersion)
        return List.of(Map.of("id", "different-artifact", "sha256", "0".repeat(64)));
      return List.of();
    }

    @Override
    public int update(String sql, Object... args) {
      if (failInsert && sql.startsWith("INSERT"))
        throw new DuplicateKeyException("synthetic identity conflict");
      writes.add(Arrays.asList(args));
      return 1;
    }
  }

  static Store store(Db db) {
    try {
      return new Store(
          db, new ImmediateTx(), Files.createTempDirectory("marine-java-review-").toString());
    } catch (java.io.IOException e) {
      throw new RuntimeException(e);
    }
  }

  static Map<String, Object> evaluation() {
    var weight =
        Map.<String, Object>of(
            "id",
            "custom-v1",
            "version",
            "v1",
            "sha256",
            "0".repeat(64),
            "metadata",
            Map.of(
                "classes",
                Support.EN,
                "training",
                Map.of("model_id", "custom", "purpose", "formal")));
    var ap = new HashMap<String, Object>();
    for (int i = 0; i < 10; i++) ap.put("" + i, .5);
    return Map.of(
        "schema_version",
        1,
        "evaluation",
        Map.of(
            "id",
            "eval-1",
            "model_id",
            "custom",
            "weight",
            weight,
            "dataset",
            Map.of(
                "id",
                "data-1",
                "name",
                "Test ten classes",
                "fingerprint",
                "1".repeat(64),
                "metadata",
                Map.of()),
            "protocol",
            Map.of("id", "protocol-1", "definition", Map.of()),
            "metrics",
            Map.of(
                "map50",
                .5,
                "map50_95",
                .5,
                "precision",
                .5,
                "recall",
                .5,
                "latency_ms",
                2.,
                "per_class_ap",
                ap),
            "metadata",
            Map.of(
                "provenance",
                "real",
                "timing_conditions",
                Map.of("hardware", "fake test double"))));
  }
}
