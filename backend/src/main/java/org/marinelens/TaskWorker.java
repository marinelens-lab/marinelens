package org.marinelens;

import static org.marinelens.Support.*;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class TaskWorker {
  final Store s;
  final ModelApi models;
  final boolean enabled, testMode;
  final int timeout, lease;

  TaskWorker(
      Store s,
      ModelApi models,
      @Value("${app.queue-enabled}") boolean enabled,
      @Value("${app.test-mode}") boolean testMode,
      @Value("${app.task-timeout-seconds}") int timeout,
      @Value("${app.lease-seconds}") int lease) {
    this.s = s;
    this.models = models;
    this.enabled = enabled;
    this.testMode = testMode;
    this.timeout = timeout;
    this.lease = lease;
    require(lease > timeout + 10, 500, "任务租约须比推理超时长至少 10 秒");
  }

  @EventListener(ApplicationReadyEvent.class)
  void fixtures() {
    if (!testMode) return;
    require(
        s.db.queryForObject("SELECT DATABASE()", String.class).endsWith("_test"),
        500,
        "测试模式必须使用名称以 _test 结尾的独立数据库");
    for (String id : List.of("fixture-a", "fixture-b", "fixture-fail")) {
      s.db.update(
          "INSERT IGNORE INTO models(id,name,family,scale,adapter,source_url,init_weight,description)"
              + " VALUES(?,?,?,?,?,?,?,?)",
          id,
          "接口夹具 " + id,
          "fixture",
          "test",
          "fixture",
          "https://example.invalid/test-fixture",
          "none",
          "人工固定框，仅用于系统测试，不代表模型预测");
      s.db.update(
          "INSERT IGNORE INTO weights(id,model_id,version,sha256,metadata) VALUES(?,?,?,?,?)",
          id + "-fixture-1",
          id,
          "fixture-1",
          "0".repeat(64),
          json(Map.of("provenance", "fixture")));
    }
  }

  @Scheduled(fixedDelay = 500)
  void poll() {
    if (!enabled) return;
    s.db.update(
        "UPDATE tasks SET"
            + " status=IF(attempts<3,'QUEUED','FAILED'),error='工作进程中断，租约已过期',lease_until=NULL,claim_token=NULL"
            + " WHERE status='RUNNING' AND lease_until<UTC_TIMESTAMP(6)");
    var pending =
        s.db.queryForList(
            "SELECT * FROM tasks WHERE status='QUEUED' ORDER BY created_at,id LIMIT 1");
    if (pending.isEmpty()) return;
    var task = pending.get(0);
    String id = task.get("id").toString(), claim = id();
    if (s.db.update(
            "UPDATE tasks SET"
                + " status='RUNNING',attempts=attempts+1,error=NULL,claim_token=?,lease_until=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6))"
                + " WHERE id=? AND status='QUEUED'",
            claim,
            lease,
            id)
        != 1) return;
    try {
      var image = s.ownImage(task.get("image_id").toString(), task.get("user_id").toString());
      String stored = image.get("storage_name").toString();
      String boundary = "MarineLens" + id();
      var out = new ByteArrayOutputStream();
      var fields = new LinkedHashMap<String, String>();
      fields.put("request_id", id);
      fields.put("image_id", task.get("image_id").toString());
      fields.put("model_id", task.get("model_id").toString());
      fields.put("weight_version", task.get("weight_version").toString());
      fields.put("confidence", obj(task.get("parameters")).get("confidence").toString());
      for (var e : fields.entrySet())
        out.write(
            ("--"
                    + boundary
                    + "\r\nContent-Disposition: form-data; name=\""
                    + e.getKey()
                    + "\"\r\n\r\n"
                    + e.getValue()
                    + "\r\n")
                .getBytes(StandardCharsets.UTF_8));
      out.write(
          ("--"
                  + boundary
                  + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"image"
                  + (stored.endsWith(".png") ? ".png" : ".jpg")
                  + "\"\r\nContent-Type: application/octet-stream\r\n\r\n")
              .getBytes(StandardCharsets.UTF_8));
      var payload = HttpRequest.BodyPublishers.concat(
          HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()),
          HttpRequest.BodyPublishers.ofFile(s.files.resolve(stored)),
          HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
      var response =
          models.http.send(
              HttpRequest.newBuilder(URI.create(models.algorithmUrl + "/v1/infer"))
                  .header("X-Internal-Token", models.algorithmToken)
                  .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                  .timeout(Duration.ofSeconds(timeout))
                  .POST(payload)
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      require(
          response.statusCode() == 200,
          502,
          "算法服务失败 HTTP "
              + response.statusCode()
              + "："
              + response.body().substring(0, Math.min(300, response.body().length())));
      var result = obj(response.body());
      require(
          "completed".equals(result.get("status"))
              && id.equals(result.get("request_id"))
              && task.get("image_id").equals(result.get("image_id"))
              && task.get("model_id").equals(result.get("model_id"))
              && task.get("weight_version").equals(result.get("weight_version")),
          502,
          "算法响应归属校验失败");
      var expected = s.db.queryForMap(
          "SELECT w.sha256,m.adapter FROM weights w JOIN models m ON m.id=w.model_id WHERE w.id=?",
          task.get("weight_id"));
      require(expected.get("sha256").equals(result.get("weight_sha256")), 502, "算法权重指纹不一致");
      if (result.get("metadata") instanceof Map<?, ?> metadata && metadata.get("adapter") != null)
        require(expected.get("adapter").equals(metadata.get("adapter")), 502, "算法适配器不一致");
      require(
          ((Number) image.get("width")).intValue() == ((Number) result.get("width")).intValue()
              && ((Number) image.get("height")).intValue()
                  == ((Number) result.get("height")).intValue(),
          502,
          "算法图片尺寸不一致");
      var detections =
          s.validateBoxes(
              result.get("detections"),
              ((Number) image.get("width")).intValue(),
              ((Number) image.get("height")).intValue());
      double elapsed = number(result.get("elapsed_ms"));
      require(Double.isFinite(elapsed) && elapsed >= 0, 502, "算法耗时无效");
      String provenance = Objects.toString(result.get("provenance"), "");
      require(
          "real".equals(provenance) || (testMode && "fixture".equals(provenance)), 502, "算法来源无效");
      s.tx.executeWithoutResult(
          tx -> {
            var current =
                s.db.queryForMap("SELECT status,claim_token FROM tasks WHERE id=? FOR UPDATE", id);
            if (!"RUNNING".equals(current.get("status"))
                || !claim.equals(current.get("claim_token"))) return;
            s.db.update(
                "INSERT INTO results(id,task_id,detections,elapsed_ms,provenance,metadata)"
                    + " VALUES(?,?,?,?,?,?)",
                id(),
                id,
                json(detections),
                elapsed,
                provenance,
                json(result.getOrDefault("metadata", Map.of())));
            s.db.update(
                "UPDATE tasks SET status='COMPLETED',error=NULL,lease_until=NULL,claim_token=NULL"
                    + " WHERE id=? AND claim_token=?",
                id,
                claim);
          });
    } catch (Exception e) {
      String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
      s.db.update(
          "UPDATE tasks SET status='FAILED',error=?,lease_until=NULL,claim_token=NULL WHERE id=?"
              + " AND status='RUNNING' AND claim_token=?",
          message.substring(0, Math.min(1000, message.length())),
          id,
          claim);
    }
  }
}
