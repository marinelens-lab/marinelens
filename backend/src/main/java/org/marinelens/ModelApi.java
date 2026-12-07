package org.marinelens;

import static org.marinelens.Support.*;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.time.Duration;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
class ModelApi {
  private static final Logger LOG = LoggerFactory.getLogger(ModelApi.class);
  private static final long MAX_STORED_IMAGE_BYTES = 128L * 1024 * 1024;
  final Store s;
  final String algorithmUrl, algorithmToken;
  final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

  ModelApi(
      Store s,
      @Value("${app.algorithm-url}") String url,
      @Value("${app.algorithm-token}") String token) {
    this.s = s;
    this.algorithmUrl = url;
    this.algorithmToken = token;
  }

  String prepareImage(byte[] data, String contentType, Path destination) throws IOException {
    String error = "图片暂时无法处理，请稍后重试";
    HttpResponse<InputStream> response;
    try {
      response = http.send(
          HttpRequest.newBuilder(URI.create(algorithmUrl + "/v1/enhance"))
              .version(HttpClient.Version.HTTP_1_1)
              .header("X-Internal-Token", algorithmToken)
              .header("Content-Type", contentType)
              .timeout(Duration.ofSeconds(120))
              .POST(HttpRequest.BodyPublishers.ofByteArray(data))
              .build(),
          HttpResponse.BodyHandlers.ofInputStream());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ApiError(503, error);
    } catch (HttpTimeoutException e) {
      LOG.warn("Survey image preparation timed out ({} bytes)", data.length);
      throw new ApiError(504, "图片处理超时，请稍后重试这张图片");
    } catch (IOException e) {
      LOG.warn("Could not reach image preparation service ({})", e.getClass().getSimpleName());
      throw new ApiError(503, error);
    }
    var digest = sha256Digest();
    try (var body = new DigestInputStream(response.body(), digest)) {
      require(response.statusCode() != 422, 400, "图片损坏，请另存为 JPEG 或 PNG 后上传");
      if (response.statusCode() != 200) {
        LOG.warn("Image preparation service returned HTTP {} ({} bytes)", response.statusCode(), data.length);
      }
      require(response.statusCode() == 200
          && contentType.equals(response.headers().firstValue("Content-Type").orElse("")), 503, error);
      long length = response.headers().firstValueAsLong("Content-Length").orElse(0);
      require(length > 0 && length <= MAX_STORED_IMAGE_BYTES, 502, error);
      require(Files.copy(body, destination) == length, 502, error);
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  List<Map<String, Object>> runtime() {
    try {
      var res =
          http.send(
              HttpRequest.newBuilder(URI.create(algorithmUrl + "/v1/models"))
                  .header("X-Internal-Token", algorithmToken)
                  .timeout(Duration.ofSeconds(4))
                  .GET()
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      if (res.statusCode() != 200) return List.of();
      return boxes(res.body());
    } catch (Exception e) {
      return List.of();
    }
  }

  Map<String, Object> model(String id) {
    var rows = s.db.queryForList("SELECT * FROM models WHERE id=? AND active=TRUE", id);
    require(!rows.isEmpty(), 404, "模型不存在或已下架");
    return rows.get(0);
  }

  Map<String, Object> activeWeight(String id) {
    return activeWeight(id, runtime());
  }

  Map<String, Object> activeWeight(String id, List<Map<String, Object>> runtime) {
    for (var item : runtime)
      if (id.equals(item.get("model_id")) && Boolean.TRUE.equals(item.get("ready"))) {
        var rows =
            s.db.queryForList(
                "SELECT w.* FROM weights w JOIN models m ON m.id=w.model_id"
                    + " WHERE w.model_id=? AND w.version=? AND w.sha256=? AND m.active=TRUE"
                    + " AND (? IS NULL OR m.adapter=?)",
                id,
                item.get("weight_version"),
                item.get("sha256"),
                item.get("adapter"),
                item.get("adapter"));
        if (!rows.isEmpty()) return rows.get(0);
      }
    return null;
  }

  /** Resolve a task's pinned artifact independently of the default for new tasks. */
  Map<String, Object> availableWeight(String modelId, String weightId) {
    var rows =
        s.db.queryForList(
            "SELECT w.*,m.adapter FROM weights w JOIN models m ON m.id=w.model_id"
                + " WHERE w.id=? AND w.model_id=? AND m.active=TRUE",
            weightId,
            modelId);
    if (rows.isEmpty()) return null;
    var weight = rows.get(0);
    for (var model : runtime()) {
      if (!modelId.equals(model.get("model_id"))) continue;
      var versions = new ArrayList<Map<?, ?>>();
      if (model.get("available_versions") instanceof List<?> available)
        for (Object item : available) if (item instanceof Map<?, ?> version) versions.add(version);
      versions.add(model); // Older services expose only the current artifact.
      for (var version : versions)
        if (Boolean.TRUE.equals(version.get("ready"))
            && weight.get("version").equals(version.get("weight_version"))
            && weight.get("sha256").equals(version.get("sha256"))
            && weight.get("adapter").equals(version.get("adapter"))) return weight;
    }
    return null;
  }

  @GetMapping("/models")
  List<Map<String, Object>> models() {
    return summaries(false);
  }

  List<Map<String, Object>> summaries(boolean includeInactive) {
    var runtime = runtime();
    var rows =
        s.db.queryForList(
            "SELECT * FROM models "
                + (includeInactive ? "" : "WHERE active=TRUE ")
                + "ORDER BY id");
    for (var row : rows) {
      String id = row.get("id").toString();
      var weights =
          s.db.queryForList("SELECT * FROM weights WHERE model_id=? ORDER BY created_at DESC", id);
      for (var w : weights) w.put("metadata", obj(w.get("metadata")));
      var active = activeWeight(id, runtime);
      var service =
          runtime.stream()
              .filter(m -> id.equals(m.get("model_id")))
              .findFirst()
              .orElse(Map.of("ready", false, "reason", "算法服务未连接或尚未注册此模型"));
      boolean listed = Boolean.TRUE.equals(row.get("active"));
      String reason =
          !listed
              ? "模型已下架，新任务不可选"
              : active != null
                  ? ""
                  : weights.isEmpty()
                      ? "尚未登记正式权重"
                      : !Boolean.TRUE.equals(service.get("ready"))
                          ? Objects.toString(service.get("reason"), "服务或权重未就绪")
                          : "算法服务与数据库的权重版本、指纹或适配器不一致";
      Object candidate =
          active != null ? active.get("id") : weights.isEmpty() ? null : weights.get(0).get("id");
      boolean evaluated =
          candidate != null
              && s.db.queryForObject(
                      "SELECT COUNT(*) FROM evaluations WHERE weight_id=?",
                      Integer.class,
                      candidate)
                  > 0;
      row.put("evaluation_status", evaluated ? "已评测" : "待评测");
      row.put("readiness_reason", reason);
      row.put(
          "state",
          !listed
              ? "已下架"
              : active != null
                  ? evaluated ? "可用" : "待评测"
                  : weights.isEmpty() ? "待登记权重" : "服务或权重未就绪");
      row.put("can_infer", active != null);
      row.put("active_weight", active);
      row.put("weights", weights);
      row.put("classes", EN);
      row.put(
          "runtime",
          runtime.stream()
              .filter(m -> id.equals(m.get("model_id")))
              .findFirst()
              .orElse(Map.of("ready", false)));
    }
    return rows;
  }

  @GetMapping("/models/{id}")
  Map<String, Object> detail(@PathVariable String id) {
    model(id);
    var row =
        models().stream()
            .filter(m -> id.equals(m.get("id")))
            .findFirst()
            .orElseThrow(() -> new ApiError(404, "模型不存在或已下架"));
    var evals =
        s.db.queryForList(
            "SELECT e.*,d.name dataset_name,d.fingerprint,p.definition FROM evaluations e JOIN"
                + " weights w ON w.id=e.weight_id JOIN dataset_versions d ON d.id=e.dataset_id JOIN"
                + " protocols p ON p.id=e.protocol_id WHERE w.model_id=? ORDER BY e.created_at"
                + " DESC",
            id);
    for (var e : evals) {
      e.put("metrics", obj(e.get("metrics")));
      e.put("metadata", obj(e.get("metadata")));
      e.put("definition", obj(e.get("definition")));
    }
    row.put("evaluations", evals);
    return row;
  }

  @GetMapping("/leaderboards")
  List<Map<String, Object>> boards() {
    var rows =
        s.db.queryForList(
            "SELECT id,cohort,created_at,snapshot FROM leaderboards ORDER BY created_at DESC,id"
                + " DESC");
    for (var row : rows) {
      var snapshot = obj(row.remove("snapshot"));
      var context = (Map<String, Object>) snapshot.get("context");
      var dataset = (Map<String, Object>) context.get("dataset");
      row.put("dataset_name", dataset.get("name"));
      row.put("member_count", ((List<?>) snapshot.get("members")).size());
    }
    return rows;
  }

  @PostMapping("/leaderboards/{id}/rank")
  Map<String, Object> rank(@PathVariable String id, @RequestBody Map<String, Object> b) {
    var rows = s.db.queryForList("SELECT * FROM leaderboards WHERE id=?", id);
    require(!rows.isEmpty(), 404, "榜单版本不存在");
    var snapshot = obj(rows.get(0).get("snapshot"));
    var cohort = (List<Map<String, Object>>) snapshot.get("members");
    var weights = new LinkedHashMap<String, Double>();
    if (b.get("weights") instanceof Map<?, ?> w)
      for (var e : w.entrySet()) {
        require(e.getValue() instanceof Number, 400, "权重必须是数字");
        weights.put(e.getKey().toString(), number(e.getValue()));
      }
    var visible = new HashSet<String>();
    if (b.get("visible_model_ids") instanceof List<?> ids)
      ids.forEach(v -> visible.add(v.toString()));
    var result = new LinkedHashMap<>(Ranking.calculate(cohort, weights, visible));
    result.put("version", id);
    result.put("context", snapshot.get("context"));
    return result;
  }
}
