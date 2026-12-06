package org.marinelens;

import static org.marinelens.Support.*;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

@RestController
class ImportApi {
  final Store s;
  final String token;
  final boolean testMode;

  ImportApi(
      Store s,
      @Value("${app.import-token}") String token,
      @Value("${app.test-mode}") boolean testMode) {
    this.s = s;
    this.token = token;
    this.testMode = testMode;
  }

  static Object sorted(Object o) {
    if (o instanceof Map<?, ?> m) {
      var t = new TreeMap<String, Object>();
      m.forEach((k, v) -> t.put(k.toString(), sorted(v)));
      return t;
    }
    if (o instanceof List<?> l) return l.stream().map(ImportApi::sorted).toList();
    return o;
  }

  static String canonical(Object o) {
    return json(sorted(o));
  }

  @PostMapping("/api/weights/import")
  Map<String, Object> importWeight(
      @RequestHeader(value = "X-Import-Token", defaultValue = "") String supplied,
      @RequestBody Map<String, Object> b) {
    require(
        java.security.MessageDigest.isEqual(
            token.getBytes(java.nio.charset.StandardCharsets.UTF_8),
            supplied.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
        403,
        "导入凭据无效");
    return registerWeightDocument(b);
  }

  Map<String, Object> registerWeightDocument(Map<String, Object> b) {
    try {
      require(
          b.get("schema_version") instanceof Number
              && ((Number) b.get("schema_version")).intValue() == 1,
          400,
          "导入格式版本无效");
      return s.tx.execute(
          tx -> {
            var w = (Map<String, Object>) b.get("weight");
            String id = w.get("id").toString(),
                mid = w.get("model_id").toString(),
                version = w.get("version").toString(),
                sha = w.get("sha256").toString();
            require(
                id.matches("[a-zA-Z0-9_.-]{1,100}")
                    && mid.matches("[a-zA-Z0-9_.-]{1,60}")
                    && version.matches("[a-zA-Z0-9_.-]{1,80}")
                    && sha.matches("[0-9a-f]{64}"),
                400,
                "权重编号或指纹无效");
            var metadata = (Map<String, Object>) w.get("metadata");
            var training = (Map<String, Object>) metadata.get("training");
            boolean fixture = testMode && "fixture".equals(metadata.get("provenance"));
            require(
                fixture
                    || (EN.equals(metadata.get("classes"))
                        && mid.equals(training.get("model_id"))
                        && !Boolean.TRUE.equals(training.get("smoke_only"))
                        && "formal".equals(training.get("purpose"))),
                400,
                "需要正式训练与十类来源；不能登记 smoke 或 pilot");
            require(
                !s.db.queryForList("SELECT id FROM models WHERE id=?", mid).isEmpty(),
                400,
                "模型未注册");
            immutable("weights", id, "metadata", metadata);
            var old = s.db.queryForList("SELECT * FROM weights WHERE id=?", id);
            if (!old.isEmpty()) {
              require(
                  mid.equals(old.get(0).get("model_id"))
                      && version.equals(old.get(0).get("version"))
                      && sha.equals(old.get(0).get("sha256")),
                  409,
                  "权重版本身份冲突");
              return Map.<String, Object>of("ok", true, "idempotent", true, "weight_id", id);
            }
            s.db.update(
                "INSERT INTO weights(id,model_id,version,sha256,metadata) VALUES(?,?,?,?,?)",
                id,
                mid,
                version,
                sha,
                canonical(metadata));
            return Map.<String, Object>of("ok", true, "idempotent", false, "weight_id", id);
          });
    } catch (ClassCastException | NullPointerException e) {
      throw new ApiError(400, "权重字段缺失或类型错误");
    } catch (org.springframework.dao.DuplicateKeyException e) {
      throw new ApiError(409, "权重编号或模型版本已绑定其他身份");
    }
  }

  void immutable(String table, String id, String stored, Object desired) {
    var rows = s.db.queryForList("SELECT " + stored + " FROM " + table + " WHERE id=?", id);
    if (!rows.isEmpty())
      require(
          JSON.valueToTree(obj(rows.get(0).get(stored))).equals(JSON.valueToTree(desired)),
          409,
          "已存在版本的内容不同：" + id);
  }

  @PostMapping("/api/import")
  Map<String, Object> importEvaluation(
      @RequestHeader(value = "X-Import-Token", defaultValue = "") String supplied,
      @RequestBody Map<String, Object> b) {
    require(
        java.security.MessageDigest.isEqual(
            token.getBytes(java.nio.charset.StandardCharsets.UTF_8),
            supplied.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
        403,
        "导入凭据无效");
    return registerEvaluationDocument(b);
  }

  Map<String, Object> registerEvaluationDocument(Map<String, Object> b) {
    try {
      return s.tx.execute(tx -> doImport(b));
    } catch (ClassCastException | NullPointerException e) {
      throw new ApiError(400, "导入字段缺失或类型错误");
    } catch (org.springframework.dao.DuplicateKeyException e) {
      throw new ApiError(409, "评测、权重或数据版本身份冲突，请核对版本编号");
    }
  }

  /** Validate structure before uploading or loading a checkpoint; no DB writes here. */
  void validateEvaluationDocument(Map<String, Object> b) {
    require(
        b != null
            && b.get("schema_version") instanceof Number
            && number(b.get("schema_version")) == 1,
        400,
        "导入格式版本无效");
    var evaluation = objectField(b, "evaluation");
    requiredString(evaluation, "id", 100);
    requiredString(evaluation, "model_id", 60);
    var weight = objectField(evaluation, "weight");
    requiredString(weight, "id", 100);
    requiredString(weight, "version", 80);
    requiredString(weight, "sha256", 64);
    objectField(weight, "metadata");
    var dataset = objectField(evaluation, "dataset");
    requiredString(dataset, "id", 100);
    requiredString(dataset, "name", 100);
    requiredString(dataset, "fingerprint", 64);
    objectField(dataset, "metadata");
    var protocol = objectField(evaluation, "protocol");
    requiredString(protocol, "id", 100);
    objectField(protocol, "definition");
    var metrics = objectField(evaluation, "metrics");
    objectField(metrics, "per_class_ap");
    if (metrics.containsKey("missing_reasons")) objectField(metrics, "missing_reasons");
    var metadata = objectField(evaluation, "metadata");
    requiredString(metadata, "provenance", 40);
    objectField(metadata, "timing_conditions");
  }

  private static Map<String, Object> objectField(Map<String, Object> parent, String field) {
    require(parent.get(field) instanceof Map, 400, "评测字段 " + field + " 缺失或必须为对象");
    return (Map<String, Object>) parent.get(field);
  }

  private static String requiredString(Map<String, Object> parent, String field, int max) {
    Object value = parent.get(field);
    require(
        value instanceof String && !((String) value).isBlank() && ((String) value).length() <= max,
        400,
        "评测字段 " + field + " 缺失、类型错误或长度超限");
    return (String) value;
  }

  Map<String, Object> doImport(Map<String, Object> b) {
    validateEvaluationDocument(b);
    var e = (Map<String, Object>) b.get("evaluation");
    var weight = (Map<String, Object>) e.get("weight");
    var data = (Map<String, Object>) e.get("dataset");
    var protocol = (Map<String, Object>) e.get("protocol");
    var metrics = (Map<String, Object>) e.get("metrics");
    var metadata = (Map<String, Object>) e.get("metadata");
    String mid = e.get("model_id").toString(),
        eid = e.get("id").toString(),
        wid = weight.get("id").toString(),
        did = data.get("id").toString(),
        pid = protocol.get("id").toString();
    for (String id : List.of(mid, eid, wid, did, pid))
      require(id.matches("[a-zA-Z0-9_.-]{1,100}"), 400, "版本标识无效");
    require(
        weight.get("sha256").toString().matches("[0-9a-f]{64}")
            && data.get("fingerprint").toString().matches("[0-9a-f]{64}"),
        400,
        "SHA256 指纹无效");
    require(
        "real".equals(metadata.get("provenance"))
            || (testMode && "fixture".equals(metadata.get("provenance"))),
        400,
        "正式导入必须注明 real 来源；夹具仅测试模式允许");
    require(metadata.get("timing_conditions") instanceof Map<?, ?>, 400, "缺少计时条件");
    require(!s.db.queryForList("SELECT id FROM models WHERE id=?", mid).isEmpty(), 400, "模型未注册");
    var reasons = (Map<String, Object>) metrics.getOrDefault("missing_reasons", Map.of());
    for (String key : Ranking.METRICS) {
      Object v = metrics.get(key);
      if (v == null) require(reasons.containsKey(key), 400, "缺少指标原因：" + key);
      else
        require(
            v instanceof Number
                && Double.isFinite(number(v))
                && number(v) >= 0
                && (key.equals("latency_ms") || number(v) <= 1),
            400,
            "指标范围无效：" + key);
    }
    var ap = (Map<String, Object>) metrics.get("per_class_ap");
    for (int i = 0; i < 10; i++) {
      String key = "" + i;
      Object v = ap.get(key);
      require(ap.containsKey(key), 400, "各类 AP 必须包含十类");
      if (v != null)
        require(
            v instanceof Number && Double.isFinite(number(v)) && number(v) >= 0 && number(v) <= 1,
            400,
            "AP 应在 0–1");
      else require(reasons.containsKey("ap_" + i), 400, "缺少类别 AP 缺失原因");
    }
    String digest = hash(canonical(b));
    var existing = s.db.queryForList("SELECT content_hash FROM evaluations WHERE id=?", eid);
    if (!existing.isEmpty()) {
      require(digest.equals(existing.get(0).get("content_hash")), 409, "评测 ID 已绑定其他内容");
      return Map.of("ok", true, "idempotent", true, "evaluation_id", eid);
    }
    immutable("weights", wid, "metadata", weight.get("metadata"));
    immutable("dataset_versions", did, "metadata", data.get("metadata"));
    immutable("protocols", pid, "definition", protocol.get("definition"));
    var oldW = s.db.queryForList("SELECT * FROM weights WHERE id=?", wid);
    if (!oldW.isEmpty())
      require(
          mid.equals(oldW.get(0).get("model_id"))
              && weight.get("version").equals(oldW.get(0).get("version"))
              && weight.get("sha256").equals(oldW.get(0).get("sha256")),
          409,
          "权重身份冲突");
    var version =
        s.db.queryForList(
            "SELECT id,sha256 FROM weights WHERE model_id=? AND version=?",
            mid,
            weight.get("version"));
    require(
        version.isEmpty()
            || wid.equals(version.get(0).get("id"))
                && weight.get("sha256").equals(version.get(0).get("sha256")),
        409,
        "该模型权重版本已绑定其他身份");
    var oldD = s.db.queryForList("SELECT * FROM dataset_versions WHERE id=?", did);
    if (!oldD.isEmpty())
      require(data.get("fingerprint").equals(oldD.get(0).get("fingerprint")), 409, "数据指纹冲突");
    if (oldW.isEmpty())
      s.db.update(
          "INSERT INTO weights(id,model_id,version,sha256,metadata) VALUES(?,?,?,?,?)",
          wid,
          mid,
          weight.get("version"),
          weight.get("sha256"),
          canonical(weight.get("metadata")));
    s.db.update(
        "INSERT IGNORE INTO dataset_versions VALUES(?,?,?,?)",
        did,
        data.get("name"),
        data.get("fingerprint"),
        canonical(data.get("metadata")));
    s.db.update(
        "INSERT IGNORE INTO protocols VALUES(?,?)", pid, canonical(protocol.get("definition")));
    var context =
        Map.of(
            "dataset",
            data,
            "protocol",
            protocol,
            "timing_conditions",
            metadata.get("timing_conditions"),
            "provenance",
            metadata.get("provenance"));
    String cohort = "cohort-" + hash(canonical(context)).substring(0, 24);
    s.db.update(
        "INSERT INTO"
            + " evaluations(id,weight_id,dataset_id,protocol_id,cohort,content_hash,metrics,metadata)"
            + " VALUES(?,?,?,?,?,?,?,?)",
        eid,
        wid,
        did,
        pid,
        cohort,
        digest,
        canonical(metrics),
        canonical(metadata));
    // Serialize snapshots for this cohort; the just-imported run explicitly replaces this model's
    // active evaluation.
    s.db.queryForList("SELECT id FROM dataset_versions WHERE id=? FOR UPDATE", did);
    var previous =
        s.db.queryForList(
            "SELECT snapshot FROM leaderboards WHERE cohort=? ORDER BY created_at DESC,id DESC"
                + " LIMIT 1",
            cohort);
    var members = new ArrayList<Map<String, Object>>();
    if (!previous.isEmpty())
      members.addAll(
          (List<Map<String, Object>>) obj(previous.get(0).get("snapshot")).get("members"));
    members.removeIf(m -> mid.equals(m.get("model_id")));
    members.add(
        Map.of(
            "model_id",
            mid,
            "weight_id",
            wid,
            "weight_version",
            weight.get("version"),
            "evaluation_id",
            eid,
            "metrics",
            metrics,
            "metadata",
            metadata));
    members.sort(Comparator.comparing(m -> m.get("model_id").toString()));
    String board = "board-" + hash(canonical(members)).substring(0, 24);
    s.db.update(
        "INSERT INTO leaderboards(id,cohort,snapshot) VALUES(?,?,?)",
        board,
        cohort,
        canonical(Map.of("members", members, "context", context)));
    return Map.of(
        "ok",
        true,
        "idempotent",
        false,
        "evaluation_id",
        eid,
        "leaderboard_id",
        board,
        "cohort",
        cohort);
  }
}
