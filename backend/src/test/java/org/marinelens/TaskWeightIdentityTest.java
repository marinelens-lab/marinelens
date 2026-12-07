package org.marinelens;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class TaskWeightIdentityTest {
  static final String OLD_SHA = "1".repeat(64), NEW_SHA = "2".repeat(64);

  static Map<String, Object> weight(String version, String sha) {
    return Map.of(
        "id",
        "custom-" + version,
        "model_id",
        "custom",
        "version",
        version,
        "sha256",
        sha,
        "adapter",
        "YOLO");
  }

  static class TaskStore extends Store {
    Object pinnedWeight = "custom-v1";

    TaskStore(ReviewTestSupport.Db db) throws Exception {
      super(
          db,
          new ReviewTestSupport.ImmediateTx(),
          Files.createTempDirectory("marine-task-test-").toString());
    }

    @Override
    Map<String, Object> ownImage(String id, String uid, boolean lock) {
      return Map.of("id", id);
    }

    @Override
    Map<String, Object> ownTask(String id, String uid) {
      var row =
          new HashMap<String, Object>(Map.of(
              "id", id, "image_id", "image-1", "model_id", "custom", "status", "FAILED"));
      row.put("weight_id", pinnedWeight);
      return row;
    }
  }

  static class Models extends ModelApi {
    int activeCalls, availableCalls;
    Map<String, Object> historical = weight("v1", OLD_SHA);

    Models(Store store) {
      super(store, "http://unused.invalid", "unused");
    }

    @Override
    Map<String, Object> model(String id) {
      return Map.of("id", id);
    }

    @Override
    Map<String, Object> activeWeight(String id) {
      activeCalls++;
      return weight("v2", NEW_SHA);
    }

    @Override
    Map<String, Object> availableWeight(String model, String weight) {
      availableCalls++;
      return historical;
    }
  }

  MockHttpServletRequest request() {
    var req = new MockHttpServletRequest();
    req.setAttribute("uid", "test-user");
    return req;
  }

  Map<String, Object> body(String version, String sha) {
    return Map.of(
        "image_ids",
        List.of("image-1"),
        "model_ids",
        List.of("custom"),
        "expected_weights",
        Map.of("custom", Map.of("version", version, "sha256", sha)));
  }

  Map<?, ?> child(Map<String, Object> response) {
    return (Map<?, ?>) ((List<?>) response.get("children")).get(0);
  }

  @Test
  void staleVersionOrFingerprintCannotCreateTasks() throws Exception {
    for (var choice : List.of(body("v1", OLD_SHA), body("v2", OLD_SHA))) {
      var db = new ReviewTestSupport.Db();
      var store = new TaskStore(db);
      var models = new Models(store);
      var result = child(new Business(store, models).createTasks(request(), choice));
      assertEquals(false, result.get("ok"));
      assertEquals(409, result.get("status"));
      assertTrue(db.writes.isEmpty());
    }
  }

  @Test
  void matchingSelectionAndLegacyRequestUseCurrentArtifact() throws Exception {
    var db = new ReviewTestSupport.Db();
    var store = new TaskStore(db);
    var models = new Models(store);
    var business = new Business(store, models);
    assertEquals(true, child(business.createTasks(request(), body("v2", NEW_SHA))).get("ok"));
    assertEquals(
        true,
        child(
                business.createTasks(
                    request(),
                    Map.of("image_ids", List.of("image-1"), "model_ids", List.of("custom"))))
            .get("ok"));
    assertEquals(2, db.writes.size());
    for (var args : db.writes) {
      assertEquals("custom-v2", args.get(4));
      assertEquals("v2", args.get(5));
    }
  }

  @Test
  void incompleteExpectedIdentityIs400WithoutAnyInsert() throws Exception {
    var db = new ReviewTestSupport.Db();
    var store = new TaskStore(db);
    var bad =
        Map.<String, Object>of(
            "image_ids",
            List.of("image-1"),
            "model_ids",
            List.of("custom"),
            "expected_weights",
            Map.of());
    var error =
        assertThrows(
            ApiError.class,
            () -> new Business(store, new Models(store)).createTasks(request(), bad));
    assertEquals(400, error.status);
    assertTrue(db.writes.isEmpty());
  }

  @Test
  void retryUsesPinnedHistoricalWeightAfterDefaultUpgrade() throws Exception {
    var db = new ReviewTestSupport.Db();
    var store = new TaskStore(db);
    var models = new Models(store);
    new Business(store, models).retry(request(), "task-1");
    assertEquals(0, models.activeCalls);
    assertEquals(1, models.availableCalls);
    assertEquals("custom-v1", db.writes.get(0).get(0));
    assertEquals("v1", db.writes.get(0).get(1));
  }

  @Test
  void unavailableHistoricalWeightDoesNotSilentlyUseNewVersion() throws Exception {
    var db = new ReviewTestSupport.Db();
    var store = new TaskStore(db);
    var models = new Models(store);
    models.historical = null;
    var error =
        assertThrows(ApiError.class, () -> new Business(store, models).retry(request(), "task-1"));
    assertEquals(409, error.status);
    assertEquals(0, models.activeCalls);
    assertTrue(db.writes.isEmpty());
  }

  @Test
  void unboundFailedTaskCanStillRetryWithCurrentDefault() throws Exception {
    var db = new ReviewTestSupport.Db();
    var store = new TaskStore(db);
    store.pinnedWeight = null;
    var models = new Models(store);
    new Business(store, models).retry(request(), "task-1");
    assertEquals(1, models.activeCalls);
    assertEquals(0, models.availableCalls);
    assertEquals("custom-v2", db.writes.get(0).get(0));
  }
}
