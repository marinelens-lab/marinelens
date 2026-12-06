package org.marinelens;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class AvailableWeightTest {
  static class Models extends ModelApi {
    List<Map<String, Object>> available = List.of();

    Models(Store store) {
      super(store, "http://unused.invalid", "unused");
    }

    @Override
    List<Map<String, Object>> runtime() {
      return available;
    }
  }

  Map<String, Object> entry(String version, String sha, String adapter, boolean ready) {
    return Map.of("weight_version", version, "sha256", sha, "adapter", adapter, "ready", ready);
  }

  @Test
  void historicalArtifactRequiresMatchingIdentityAndAdapter() {
    var db = new ReviewTestSupport.Db();
    db.storedWeight = TaskWeightIdentityTest.weight("v1", TaskWeightIdentityTest.OLD_SHA);
    var api = new Models(ReviewTestSupport.store(db));
    var old = entry("v1", TaskWeightIdentityTest.OLD_SHA, "YOLO", true);
    api.available =
        List.of(
            Map.of(
                "model_id",
                "custom",
                "weight_version",
                "v2",
                "sha256",
                TaskWeightIdentityTest.NEW_SHA,
                "adapter",
                "YOLO",
                "ready",
                true,
                "available_versions",
                List.of(old)));
    assertEquals("custom-v1", api.availableWeight("custom", "custom-v1").get("id"));
    for (var invalid :
        List.of(
            entry("v1", TaskWeightIdentityTest.NEW_SHA, "YOLO", true),
            entry("v1", TaskWeightIdentityTest.OLD_SHA, "RTDETR", true),
            entry("v1", TaskWeightIdentityTest.OLD_SHA, "YOLO", false))) {
      api.available = List.of(Map.of("model_id", "custom", "available_versions", List.of(invalid)));
      assertNull(api.availableWeight("custom", "custom-v1"));
    }
  }

  @Test
  void missingOrUnlistedDatabaseWeightIsNotAvailableAndLegacyServiceStillWorks() {
    var db = new ReviewTestSupport.Db();
    var api = new Models(ReviewTestSupport.store(db));
    api.available =
        List.of(new HashMap<>(entry("v1", TaskWeightIdentityTest.OLD_SHA, "YOLO", true)));
    api.available.get(0).put("model_id", "custom");
    assertNull(api.availableWeight("custom", "custom-v1"));
    db.storedWeight = TaskWeightIdentityTest.weight("v1", TaskWeightIdentityTest.OLD_SHA);
    assertNotNull(api.availableWeight("custom", "custom-v1"));
  }
}
