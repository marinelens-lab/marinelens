package org.marinelens;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class RegistrationErrorsTest {
  @Test
  void malformedEvaluationUploadReturns400WithoutContactingAlgorithm() throws Exception {
    var db = new ReviewTestSupport.Db();
    var store = ReviewTestSupport.store(db);
    var models = new ModelApi(store, "http://unused.invalid", "unused");
    var importer = new ImportApi(store, "unused", false);
    var mvc =
        MockMvcBuilders.standaloneSetup(new ModelManagementApi(store, models, importer))
            .setControllerAdvice(new ApiErrors())
            .build();
    var doc =
        Map.<String, Object>of(
            "schema_version",
            1,
            "evaluation",
            Map.of(
                "id",
                "eval-1",
                "model_id",
                "custom",
                "weight",
                Map.of(
                    "id",
                    "custom-v1",
                    "version",
                    "v1",
                    "sha256",
                    "0".repeat(64),
                    "metadata",
                    Map.of())));
    mvc.perform(
            multipart("/api/admin/models/custom/weights")
                .file(
                    new MockMultipartFile(
                        "file", "model.pt", "application/octet-stream", new byte[] {1}))
                .file(
                    new MockMultipartFile(
                        "proof",
                        "proof.json",
                        "application/json",
                        Support.json(doc).getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .param("trusted", "true")
                .requestAttr("uid", "test-user"))
        .andExpect(status().isBadRequest());
    assertTrue(db.writes.isEmpty());
  }

  @Test
  void malformedNestedEvaluationIsAClientErrorBeforeAnyServiceCall() {
    var importer = new ImportApi(null, "unused", false);
    var bad =
        Map.<String, Object>of(
            "schema_version",
            1,
            "evaluation",
            Map.of(
                "id",
                "eval-1",
                "model_id",
                "custom",
                "weight",
                Map.of(
                    "id",
                    "custom-v1",
                    "version",
                    "v1",
                    "sha256",
                    "0".repeat(64),
                    "metadata",
                    Map.of())));
    var error = assertThrows(ApiError.class, () -> importer.validateEvaluationDocument(bad));
    assertEquals(400, error.status);
    assertTrue(error.getMessage().contains("dataset"));
  }

  @Test
  void serverFailureCategoriesDoNotMisreportPermanentInputAsNetworkOutage() {
    assertEquals(400, ModelManagementApi.registrationFailure(new ClassCastException()).status);
    assertEquals(
        409, ModelManagementApi.registrationFailure(new DuplicateKeyException("conflict")).status);
    assertEquals(
        502, ModelManagementApi.registrationFailure(new HttpTimeoutException("timeout")).status);
    assertEquals(
        502, ModelManagementApi.registrationFailure(new IOException("connection failed")).status);
    assertEquals(
        500,
        ModelManagementApi.registrationFailure(new IllegalStateException("unexpected")).status);
    var known = new ApiError(409, "immutable identity");
    assertSame(known, ModelManagementApi.registrationFailure(known));
  }

  @Test
  void importedEvaluationAndWeightUniqueConflictsRemain409() {
    var db = new ReviewTestSupport.Db();
    var store = ReviewTestSupport.store(db);
    var importer = new ImportApi(store, "unused", false);
    var document = ReviewTestSupport.evaluation();
    db.failInsert = true;
    var evaluationError =
        assertThrows(ApiError.class, () -> importer.registerEvaluationDocument(document));
    assertEquals(409, evaluationError.status);
    var weight =
        new HashMap<>((Map<String, Object>) ((Map<?, ?>) document.get("evaluation")).get("weight"));
    weight.put("model_id", "custom");
    var weightError =
        assertThrows(
            ApiError.class,
            () -> importer.registerWeightDocument(Map.of("schema_version", 1, "weight", weight)));
    assertEquals(409, weightError.status);
  }

  @Test
  void modelVersionIdentityConflictIsDetectedBeforeWritingEvaluation() {
    var db = new ReviewTestSupport.Db();
    db.conflictingVersion = true;
    var importer = new ImportApi(ReviewTestSupport.store(db), "unused", false);
    var error =
        assertThrows(
            ApiError.class,
            () -> importer.registerEvaluationDocument(ReviewTestSupport.evaluation()));
    assertEquals(409, error.status);
    assertEquals(0, db.writes.size());
  }
}
