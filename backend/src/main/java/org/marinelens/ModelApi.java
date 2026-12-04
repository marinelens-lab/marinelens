package org.marinelens;

import static org.marinelens.Support.*;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
class ModelApi {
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

  @GetMapping("/models")
  List<Map<String, Object>> models() {
    var runtime = runtime();
    var rows = s.db.queryForList("SELECT * FROM models WHERE active=TRUE ORDER BY id");
    for (var row : rows) {
      String id = row.get("id").toString();
      var weights =
          s.db.queryForList("SELECT * FROM weights WHERE model_id=? ORDER BY created_at DESC", id);
      for (var w : weights) w.put("metadata", obj(w.get("metadata")));
      var active = activeWeight(id, runtime);
      String state =
          weights.isEmpty()
              ? "待训练"
              : active == null
                  ? (s.db.queryForObject(
                              "SELECT COUNT(*) FROM evaluations e JOIN weights w ON"
                                  + " w.id=e.weight_id WHERE w.model_id=?",
                              Integer.class,
                              id)
                          == 0
                      ? "待评测"
                      : "服务或权重未就绪")
                  : s.db.queryForObject(
                              "SELECT COUNT(*) FROM evaluations WHERE weight_id=?",
                              Integer.class,
                              active.get("id"))
                          == 0
                      ? "待评测"
                      : "可用";
      row.put("state", state);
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
    var row = models().stream().filter(m -> id.equals(m.get("id"))).findFirst()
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
    return s.db.queryForList(
        "SELECT id,cohort,created_at FROM leaderboards ORDER BY created_at DESC,id DESC");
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
