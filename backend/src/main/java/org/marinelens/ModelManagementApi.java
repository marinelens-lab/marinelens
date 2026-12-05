package org.marinelens;

import static org.marinelens.Support.*;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/**
 * Administrator-owned registration. Python validates a staged file before DB import and activation.
 */
@RestController
@AdminOnly
@RequestMapping("/api/admin/models")
class ModelManagementApi {
  private static final org.slf4j.Logger LOG =
      org.slf4j.LoggerFactory.getLogger(ModelManagementApi.class);
  private final Store s;
  private final ModelApi models;
  private final ImportApi importer;

  ModelManagementApi(Store s, ModelApi models, ImportApi importer) {
    this.s = s;
    this.models = models;
    this.importer = importer;
  }

  @GetMapping("/readiness")
  List<Map<String, Object>> readiness() {
    var rows = models.summaries(true);
    for (var row : rows) {
      var attempts =
          s.db.queryForList(
              "SELECT id,weight_version,status,error,created_at,completed_at FROM"
                  + " model_registration_attempts WHERE model_id=? ORDER BY created_at DESC LIMIT"
                  + " 1",
              row.get("id"));
      row.put("last_registration", attempts.isEmpty() ? null : attempts.get(0));
    }
    return rows;
  }

  @GetMapping("/{id}/registrations")
  List<Map<String, Object>> registrations(@PathVariable String id) {
    return s.db.queryForList(
        "SELECT id,weight_version,status,error,created_at,completed_at FROM"
            + " model_registration_attempts WHERE model_id=? ORDER BY created_at DESC LIMIT 20",
        id);
  }

  @PostMapping("/{id}/weights")
  Map<String, Object> register(
      HttpServletRequest request,
      @PathVariable String id,
      @RequestParam("file") MultipartFile file,
      @RequestParam("proof") MultipartFile proof,
      @RequestParam(defaultValue = "false") boolean trusted)
      throws Exception {
    require(trusted, 400, "请确认权重来自可信训练来源");
    require(
        !file.isEmpty()
            && file.getSize() <= 128L * 1024 * 1024
            && Objects.toString(file.getOriginalFilename(), "")
                .toLowerCase(Locale.ROOT)
                .endsWith(".pt"),
        400,
        "请选择不超过128MB的.pt正式权重");
    require(
        !proof.isEmpty() && proof.getSize() <= 2L * 1024 * 1024, 400, "请选择不超过2MB的训练权重元数据或评测JSON");
    var catalog = s.db.queryForList("SELECT id,adapter FROM models WHERE id=?", id);
    require(!catalog.isEmpty(), 404, "模型不存在，请先保存模型资料");
    Map<String, Object> document;
    try {
      document = obj(new String(proof.getBytes(), StandardCharsets.UTF_8));
    } catch (Exception e) {
      throw new ApiError(400, "元数据JSON无法解析");
    }
    require(
        document != null
            && document.get("schema_version") instanceof Number
            && number(document.get("schema_version")) == 1,
        400,
        "元数据格式版本无效");
    require(
        !document.containsKey("evaluation") || document.get("evaluation") instanceof Map,
        400,
        "评测元数据必须为对象");
    var evaluation =
        document.containsKey("evaluation")
            ? (Map<String, Object>) document.get("evaluation")
            : null;
    Map<String, Object> weight;
    try {
      weight = (Map<String, Object>) (evaluation != null ? evaluation : document).get("weight");
      String owner =
          Objects.toString(
              evaluation != null ? evaluation.get("model_id") : weight.get("model_id"));
      require(id.equals(owner), 400, "元数据中的模型编号与当前模型不一致");
      require(weight.get("version") instanceof String, 400, "缺少权重版本");
      require(
          ((String) weight.get("version")).matches("[a-zA-Z0-9_.-]{1,80}"),
          400,
          "权重版本格式无效，最多80位字母、数字、点、下划线或连字符");
    } catch (NullPointerException | ClassCastException e) {
      throw new ApiError(400, "元数据缺少模型及权重信息");
    }
    if (evaluation != null) importer.validateEvaluationDocument(document);
    String attempt = id();
    s.db.update(
        "INSERT INTO model_registration_attempts(id,model_id,actor_id,weight_version,status)"
            + " VALUES(?,?,?,?,'VALIDATING')",
        attempt,
        id,
        uid(request),
        weight.get("version"));
    Path upload = null;
    try {
      Path staging = s.files.resolve("model-uploads");
      Files.createDirectories(staging);
      upload = Files.createTempFile(staging, "weight-", ".pt");
      try (var input = file.getInputStream()) {
        Files.copy(input, upload, StandardCopyOption.REPLACE_EXISTING);
      }
      var validated = validate(upload, document, id, catalog.get(0).get("adapter").toString());
      Map<String, Object> imported;
      if (evaluation != null) imported = importer.registerEvaluationDocument(document);
      else imported = importer.registerWeightDocument(document);
      var activation =
          models.http.send(
              HttpRequest.newBuilder(URI.create(models.algorithmUrl + "/v1/weights/activate"))
                  .header("X-Internal-Token", models.algorithmToken)
                  .header("Content-Type", "application/json")
                  .timeout(Duration.ofSeconds(30))
                  .POST(
                      HttpRequest.BodyPublishers.ofString(
                          json(Map.of("stage_id", validated.get("stage_id")))))
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      checkResponse(activation);
      s.db.update(
          "UPDATE model_registration_attempts SET"
              + " status='READY',error=NULL,completed_at=UTC_TIMESTAMP(6) WHERE id=?",
          attempt);
      return Map.of(
          "ok",
          true,
          "registration_id",
          attempt,
          "checks",
          validated.get("checks"),
          "weight_version",
          weight.get("version"),
          "import",
          imported,
          "runtime",
          obj(activation.body()));
    } catch (Exception e) {
      ApiError failure = registrationFailure(e);
      if (failure.status == 500) LOG.error("Model registration failed for model {}", id, e);
      String reason = failure.getMessage();
      s.db.update(
          "UPDATE model_registration_attempts SET"
              + " status='FAILED',error=?,completed_at=UTC_TIMESTAMP(6) WHERE id=?",
          reason.substring(0, Math.min(1000, reason.length())),
          attempt);
      throw failure;
    } finally {
      if (upload != null) Files.deleteIfExists(upload);
    }
  }

  static ApiError registrationFailure(Exception error) {
    if (error instanceof ApiError api) return api;
    if (error instanceof org.springframework.dao.DuplicateKeyException)
      return new ApiError(409, "模型或权重版本身份冲突，请核对编号和版本");
    if (error instanceof ClassCastException || error instanceof NullPointerException)
      return new ApiError(400, "评测或权重元数据字段缺失或类型错误");
    if (error instanceof InterruptedException) {
      Thread.currentThread().interrupt();
      return new ApiError(502, "算法服务请求中断，请重试");
    }
    if (error instanceof java.io.IOException) return new ApiError(502, "上传或算法服务连接失败、超时，请重试");
    return new ApiError(500, "模型登记发生内部错误，请管理员检查服务日志");
  }

  private Map<String, Object> validate(
      Path upload, Map<String, Object> proof, String model, String adapter) throws Exception {
    String boundary = "MarineLens" + id();
    var pieces = new ArrayList<HttpRequest.BodyPublisher>();
    for (var entry : Map.of("model_id", model, "adapter", adapter, "proof", json(proof)).entrySet())
      pieces.add(
          HttpRequest.BodyPublishers.ofByteArray(
              ("--"
                      + boundary
                      + "\r\nContent-Disposition: form-data; name=\""
                      + entry.getKey()
                      + "\"\r\n\r\n"
                      + entry.getValue()
                      + "\r\n")
                  .getBytes(StandardCharsets.UTF_8)));
    pieces.add(
        HttpRequest.BodyPublishers.ofString(
            "--"
                + boundary
                + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"weight.pt\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n"));
    pieces.add(HttpRequest.BodyPublishers.ofFile(upload));
    pieces.add(HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
    var result =
        models.http.send(
            HttpRequest.newBuilder(URI.create(models.algorithmUrl + "/v1/weights/validate"))
                .header("X-Internal-Token", models.algorithmToken)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .timeout(Duration.ofSeconds(150))
                .POST(
                    HttpRequest.BodyPublishers.concat(
                        pieces.toArray(HttpRequest.BodyPublisher[]::new)))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    checkResponse(result);
    return obj(result.body());
  }

  private static void checkResponse(HttpResponse<String> response) {
    if (response.statusCode() == 200) return;
    String reason;
    try {
      reason = Objects.toString(obj(response.body()).get("detail"), "权重校验失败");
    } catch (Exception e) {
      reason = "算法服务返回错误 HTTP " + response.statusCode();
    }
    throw new ApiError(
        response.statusCode() >= 500 ? 502 : 400,
        reason.substring(0, Math.min(600, reason.length())));
  }
}
