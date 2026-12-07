package org.marinelens;

import static org.marinelens.Support.*;

import jakarta.servlet.http.HttpServletRequest;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.zip.*;
import javax.imageio.ImageIO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@Service
class Store {
  private static final Logger LOG = LoggerFactory.getLogger(Store.class);
  final JdbcTemplate db;
  final Path files;
  final TransactionTemplate tx;

  Store(JdbcTemplate db, TransactionTemplate tx, @Value("${app.storage}") String files)
      throws IOException {
    this.db = db;
    this.tx = tx;
    this.files = Path.of(files).toAbsolutePath();
    Files.createDirectories(this.files);
  }

  Map<String, Object> ownSurvey(String id, String uid) {
    var r = db.queryForList("SELECT * FROM surveys WHERE id=? AND user_id=?", id, uid);
    require(!r.isEmpty(), 404, "调查不存在");
    return r.get(0);
  }

  Map<String, Object> ownImage(String id, String uid) {
    return ownImage(id, uid, false);
  }

  Map<String, Object> ownImage(String id, String uid, boolean lock) {
    var r =
        db.queryForList(
            "SELECT i.* FROM images i JOIN surveys s ON s.id=i.survey_id WHERE i.id=? AND"
                + " s.user_id=?" + (lock ? " FOR UPDATE" : ""),
            id,
            uid);
    require(!r.isEmpty(), 404, "图片不存在");
    return r.get(0);
  }

  void deleteStoredImage(String name) {
    try {
      Files.deleteIfExists(files.resolve(name));
    } catch (IOException e) {
      LOG.warn("Could not remove stored survey image {}", name, e);
    }
  }

  Map<String, Object> ownTask(String id, String uid) {
    var r = db.queryForList("SELECT * FROM tasks WHERE id=? AND user_id=?", id, uid);
    require(!r.isEmpty(), 404, "任务不存在");
    return r.get(0);
  }

  Map<String, Object> result(String id, String uid) {
    var rows =
        db.queryForList(
            "SELECT"
                + " r.*,t.image_id,t.model_id,t.weight_version,t.parameters,t.batch_id,i.width,i.height,i.original_name,i.survey_id"
                + " FROM results r JOIN tasks t ON r.task_id=t.id JOIN images i ON i.id=t.image_id"
                + " WHERE r.id=? AND t.user_id=?",
            id,
            uid);
    require(!rows.isEmpty(), 404, "结果不存在");
    var result = rows.get(0);
    result.put("detections", boxes(result.get("detections")));
    result.put("metadata", obj(result.get("metadata")));
    result.put("parameters", obj(result.get("parameters")));
    var reviews =
        db.queryForList(
            "SELECT r.*,u.username reviewer_name FROM reviews r JOIN users u ON u.id=r.reviewer_id"
                + " WHERE result_id=? ORDER BY revision DESC",
            id);
    reviews.forEach(r -> r.put("detections", boxes(r.get("detections"))));
    result.put("reviews", reviews);
    result.put("review", reviews.isEmpty() ? null : reviews.get(0));
    return result;
  }

  List<Map<String, Object>> validateBoxes(Object value, int w, int h) {
    require(value instanceof List<?>, 400, "detections 必须为数组");
    var out = new ArrayList<Map<String, Object>>();
    require(((List<?>) value).size() <= 1000, 400, "目标框过多");
    for (Object raw : (List<?>) value) {
      require(raw instanceof Map<?, ?>, 400, "目标格式错误");
      var b = (Map<?, ?>) raw;
      require(b.get("class_id") instanceof Number, 400, "类别缺失");
      double c = number(b.get("class_id"));
      require(c == Math.rint(c) && c >= 0 && c < 10, 400, "类别必须为 0–9");
      require(
          b.get("xyxy") instanceof List<?> && ((List<?>) b.get("xyxy")).size() == 4,
          400,
          "框需四个像素坐标");
      var coords = new ArrayList<Double>();
      for (Object n : (List<?>) b.get("xyxy")) {
        require(n instanceof Number && Double.isFinite(number(n)), 400, "坐标无效");
        coords.add(number(n));
      }
      require(
          coords.get(0) >= 0
              && coords.get(1) >= 0
              && coords.get(2) <= w
              && coords.get(3) <= h
              && coords.get(2) > coords.get(0)
              && coords.get(3) > coords.get(1),
          400,
          "框超出原图或宽高无效");
      String source = "manual".equals(b.get("source")) ? "manual" : "model";
      Object confidence = b.get("confidence");
      if (source.equals("manual")) confidence = null;
      if (confidence != null)
        require(
            confidence instanceof Number
                && Double.isFinite(number(confidence))
                && number(confidence) >= 0
                && number(confidence) <= 1,
            400,
            "置信度无效");
      var item = new LinkedHashMap<String, Object>();
      item.put("id", b.get("id") == null ? id() : b.get("id").toString());
      item.put("class_id", (int) c);
      item.put("class_name", EN.get((int) c));
      item.put("confidence", confidence);
      item.put("xyxy", coords);
      item.put("source", source);
      out.add(item);
    }
    return out;
  }
}

@RestController
@RequestMapping("/api")
class Business {
  final Store s;
  final ModelApi models;

  Business(Store s, ModelApi models) {
    this.s = s;
    this.models = models;
  }

  @GetMapping("/health")
  Map<String, Object> health() {
    s.db.queryForObject("SELECT 1", Integer.class);
    return Map.of("status", "ok", "database", "mysql");
  }

  @GetMapping("/classes")
  List<Map<String, Object>> classes() {
    var rows = new ArrayList<Map<String, Object>>();
    for (int i = 0; i < 10; i++)
      rows.add(
          Map.of(
              "id",
              i,
              "english",
              EN.get(i),
              "chinese",
              ZH.get(i),
              "group",
              i == 6 ? "其他目标" : "海洋生物"));
    return rows;
  }

  @GetMapping("/surveys")
  List<Map<String, Object>> surveys(HttpServletRequest r) {
    return s.db.queryForList(
        "SELECT s.*,(SELECT COUNT(*) FROM images i WHERE i.survey_id=s.id) image_count FROM surveys"
            + " s WHERE user_id=? ORDER BY created_at DESC",
        uid(r));
  }

  @PostMapping("/surveys")
  Map<String, Object> createSurvey(HttpServletRequest r, @RequestBody Map<String, Object> b) {
    String id = id();
    saveSurvey(id, uid(r), b, false);
    return s.ownSurvey(id, uid(r));
  }

  @PutMapping("/surveys/{id}")
  Map<String, Object> editSurvey(
      HttpServletRequest r, @PathVariable String id, @RequestBody Map<String, Object> b) {
    s.ownSurvey(id, uid(r));
    saveSurvey(id, uid(r), b, true);
    return s.ownSurvey(id, uid(r));
  }

  void saveSurvey(String id, String uid, Map<String, Object> b, boolean update) {
    String name = Objects.toString(b.get("name"), "").strip();
    String location = Objects.toString(b.get("location"), "");
    String desc = Objects.toString(b.get("description"), "");
    require(
        !name.isEmpty()
            && name.length() <= 120
            && location.length() <= 255
            && desc.length() <= 10000,
        400,
        "调查字段长度无效");
    Object date = b.get("survey_date");
    if (date != null && !date.toString().isBlank()) java.time.LocalDate.parse(date.toString());
    else date = null;
    if (update)
      s.db.update(
          "UPDATE surveys SET name=?,survey_date=?,location=?,description=? WHERE id=? AND"
              + " user_id=?",
          name,
          date,
          location,
          desc,
          id,
          uid);
    else
      s.db.update(
          "INSERT INTO surveys(id,user_id,name,survey_date,location,description)"
              + " VALUES(?,?,?,?,?,?)",
          id,
          uid,
          name,
          date,
          location,
          desc);
  }

  @DeleteMapping("/surveys/{id}")
  Map<String, Object> deleteSurvey(HttpServletRequest r, @PathVariable String id) {
    s.ownSurvey(id, uid(r));
    var files =
        s.db.queryForList("SELECT storage_name FROM images WHERE survey_id=?", String.class, id);
    s.tx.executeWithoutResult(
        t -> {
          require(
              s.db.queryForObject(
                      "SELECT COUNT(*) FROM tasks t JOIN images i ON i.id=t.image_id WHERE"
                          + " i.survey_id=? AND t.status='RUNNING'",
                      Integer.class,
                      id)
                  == 0,
              409,
              "调查仍有处理中任务，请稍后删除");
          s.db.update("DELETE FROM surveys WHERE id=? AND user_id=?", id, uid(r));
        });
    files.forEach(s::deleteStoredImage);
    return Map.of("ok", true);
  }

  @PostMapping(value = "/surveys/{id}/images", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  List<Map<String, Object>> upload(
      HttpServletRequest r,
      @PathVariable String id,
      @RequestParam("files") List<MultipartFile> files) {
    s.ownSurvey(id, uid(r));
    require(files.size() <= 10, 400, "每批最多 10 张图片");
    var results = new ArrayList<Map<String, Object>>();
    for (var f : files) {
      try {
        String contentType = Objects.toString(f.getContentType(), "");
        require(f.getSize() > 0 && f.getSize() <= 10 * 1024 * 1024, 400, "图片应为 1 字节至 10MB");
        require(
            Set.of("image/jpeg", "image/png").contains(contentType),
            400,
            "只接受 JPEG/PNG 图片");
        byte[] data = f.getBytes();
        ImageHeader header;
        try {
          header = inspectUpload(data, contentType);
        } catch (IOException e) {
          throw new ApiError(400, "无法读取图片，请另存为 JPEG 或 PNG 后重试");
        }
        String format = header.format();
        int width = header.width(), height = header.height();
        String image = id(), storage = image + (format.equals("jpeg") ? ".jpg" : ".png");
        String name =
            Path.of(Objects.toString(f.getOriginalFilename(), "image").replace('\\', '/'))
                .getFileName()
                .toString();
        require(name.length() <= 255, 400, "文件名过长");
        Path destination = s.files.resolve(storage);
        try {
          String sha256 = models.prepareImage(data, contentType, destination);
          verifyStoredImage(destination, format, width, height);
          s.db.update(
              "INSERT INTO images(id,survey_id,original_name,storage_name,width,height,sha256)"
                  + " VALUES(?,?,?,?,?,?,?)",
              image,
              id,
              name,
              storage,
              width,
              height,
              sha256);
        } catch (IOException | RuntimeException e) {
          s.deleteStoredImage(storage);
          throw e;
        }
        results.add(Map.of("ok", true, "image", s.ownImage(image, uid(r))));
      } catch (Exception e) {
        results.add(
            Map.of(
                "ok",
                false,
                "file_name",
                Objects.toString(f.getOriginalFilename(), ""),
                "error",
                e instanceof ApiError ? e.getMessage() : "图片处理失败"));
      }
    }
    return results;
  }

  @GetMapping("/surveys/{id}/images")
  List<Map<String, Object>> images(HttpServletRequest r, @PathVariable String id) {
    s.ownSurvey(id, uid(r));
    return s.db.queryForList("SELECT * FROM images WHERE survey_id=? ORDER BY created_at DESC", id);
  }

  @DeleteMapping("/images/{id}")
  Map<String, Object> deleteImage(HttpServletRequest r, @PathVariable String id) {
    String userId = uid(r);
    String storage = s.tx.execute(status -> {
      var image = s.ownImage(id, userId, true);
      var active = s.db.queryForList("""
          SELECT id FROM tasks WHERE image_id=? AND status IN ('QUEUED','RUNNING') LIMIT 1 FOR UPDATE
          """, String.class, id);
      require(active.isEmpty(), 409, "这张图片还有任务排队或处理中，请在任务结束后删除");
      s.db.update("DELETE FROM images WHERE id=?", id);
      return image.get("storage_name").toString();
    });
    s.deleteStoredImage(storage);
    return Map.of("ok", true);
  }

  @GetMapping("/images/{id}/content")
  ResponseEntity<Resource> image(HttpServletRequest r, @PathVariable String id) throws IOException {
    var im = s.ownImage(id, uid(r));
    String name = im.get("storage_name").toString();
    var file = s.files.resolve(name);
    Resource resource;
    if (name.endsWith(".png")) {
      resource = new FileSystemResource(file);
    } else {
      var out = new ByteArrayOutputStream();
      ImageIO.write(ImageIO.read(file.toFile()), "png", out);
      resource = new ByteArrayResource(out.toByteArray());
    }
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .contentType(MediaType.IMAGE_PNG)
        .contentLength(resource.contentLength())
        .body(resource);
  }

  @PostMapping("/tasks")
  Map<String, Object> createTasks(HttpServletRequest r, @RequestBody Map<String, Object> b) {
    require(
        b.get("image_ids") instanceof List<?> && b.get("model_ids") instanceof List<?>,
        400,
        "请选择图片和模型");
    var images = (List<?>) b.get("image_ids");
    var modelIds = (List<?>) b.get("model_ids");
    require(
        !images.isEmpty() && images.size() <= 100 && !modelIds.isEmpty() && modelIds.size() <= 2,
        400,
        "每批 1–100 张图片、1–2 个模型");
    require(
        images.stream().allMatch(v -> v instanceof String && v.toString().length() <= 36)
            && modelIds.stream().allMatch(v -> v instanceof String && v.toString().length() <= 60),
        400,
        "图片或模型编号无效");
    Map<?, ?> expectedWeights = null;
    if (b.containsKey("expected_weights")) {
      require(b.get("expected_weights") instanceof Map, 400, "expected_weights必须为对象");
      expectedWeights = (Map<?, ?>) b.get("expected_weights");
      for (Object model : modelIds) {
        require(expectedWeights.get(model) instanceof Map, 400, "每个所选模型都需要明确的权重版本和指纹");
        var expected = (Map<?, ?>) expectedWeights.get(model);
        require(
            expected.get("version") instanceof String
                && ((String) expected.get("version")).matches("[a-zA-Z0-9_.-]{1,80}")
                && expected.get("sha256") instanceof String
                && ((String) expected.get("sha256")).matches("[0-9a-f]{64}"),
            400,
            "预期权重版本或SHA256格式无效");
      }
    }
    require(b.get("confidence") == null || b.get("confidence") instanceof Number, 400, "置信度必须是数字");
    double conf = b.get("confidence") == null ? .25 : number(b.get("confidence"));
    require(Double.isFinite(conf) && conf >= 0 && conf <= 1, 400, "置信度无效");
    String batch = id();
    var children = new ArrayList<Map<String, Object>>();
    for (Object image : images)
      for (Object model : modelIds) {
        try {
          s.ownImage(image.toString(), uid(r));
          String modelId = models.model(model.toString()).get("id").toString();
          var weight = models.activeWeight(modelId);
          if (expectedWeights != null) {
            var expected = (Map<?, ?>) expectedWeights.get(modelId);
            require(
                weight != null
                    && expected.get("version").equals(weight.get("version"))
                    && expected.get("sha256").equals(weight.get("sha256")),
                409,
                "所选评测或模型的权重版本已变化或不可用，请刷新并重新选择；未创建识别任务");
          }
          String task = id();
          String status = weight == null ? "FAILED" : "QUEUED",
              error = weight == null ? "模型待训练或算法服务尚未加载对应权重" : null;
          var created = s.tx.execute(tx -> {
            s.ownImage(image.toString(), uid(r), true);
            int inserted = s.db.update(
                "INSERT INTO"
                    + " tasks(id,batch_id,user_id,image_id,model_id,weight_id,weight_version,status,error,parameters)"
                    + " SELECT ?,?,?,?,id,?,?,?,?,? FROM models WHERE id=? AND active=TRUE",
                task,
                batch,
                uid(r),
                image,
                weight == null ? null : weight.get("id"),
                weight == null ? null : weight.get("version"),
                status,
                error,
                json(Map.of("confidence", conf, "imgsz", 640, "max_det", 100)),
                modelId);
            require(inserted == 1, 409, "模型已下架");
            return s.ownTask(task, uid(r));
          });
          children.add(Map.of("ok", true, "task", created));
        } catch (ApiError e) {
          children.add(
              Map.of(
                  "ok",
                  false,
                  "image_id",
                  image,
                  "model_id",
                  model,
                  "error",
                  e.getMessage(),
                  "status",
                  e.status));
        }
      }
    return Map.of("batch_id", batch, "children", children);
  }

  @PostMapping("/tasks/{id}/retry")
  Map<String, Object> retry(HttpServletRequest r, @PathVariable String id) {
    return s.tx.execute(
        tx -> {
          var task = s.ownTask(id, uid(r));
          require(task.get("status").equals("FAILED"), 409, "仅失败任务可以重试");
          models.model(task.get("model_id").toString());
          var weight =
              task.get("weight_id") == null
                  ? models.activeWeight(task.get("model_id").toString())
                  : models.availableWeight(
                      task.get("model_id").toString(), task.get("weight_id").toString());
          require(weight != null, 409, "任务原权重不可用或模型尚未就绪，请检查权重状态；不会改用其他版本");
          s.ownImage(task.get("image_id").toString(), uid(r), true);
          int n =
              s.db.update(
                  "UPDATE tasks SET"
                      + " status='QUEUED',attempts=0,error=NULL,lease_until=NULL,claim_token=NULL,weight_id=?,weight_version=?"
                      + " WHERE id=? AND user_id=? AND status='FAILED' AND EXISTS (SELECT 1 FROM"
                      + " models WHERE id=tasks.model_id AND active=TRUE)",
                  weight.get("id"),
                  weight.get("version"),
                  id,
                  uid(r));
          require(n == 1, 409, "任务状态已更新或模型已下架");
          return s.ownTask(id, uid(r));
        });
  }

  @GetMapping("/tasks")
  Map<String, Object> tasks(HttpServletRequest r, @RequestParam Map<String, String> q) {
    var params = new ArrayList<Object>();
    params.add(uid(r));
    String where = " WHERE t.user_id=?";
    for (var field : List.of("survey_id", "model_id", "status", "image_id"))
      if (q.containsKey(field) && !q.get(field).isBlank()) {
        where += " AND " + (field.equals("survey_id") ? "i." : "t.") + field + "=?";
        params.add(q.get(field));
      }
    if (q.containsKey("from") && !q.get("from").isBlank()) {
      java.time.LocalDateTime.parse(q.get("from").replace(' ', 'T'));
      where += " AND t.created_at>=?";
      params.add(q.get("from"));
    }
    if (q.containsKey("to") && !q.get("to").isBlank()) {
      java.time.LocalDateTime.parse(q.get("to").replace(' ', 'T'));
      where += " AND t.created_at<=?";
      params.add(q.get("to"));
    }
    String joins =
        " FROM tasks t JOIN images i ON i.id=t.image_id LEFT JOIN results r ON r.task_id=t.id LEFT"
            + " JOIN reviews v ON v.result_id=r.id AND v.revision=(SELECT MAX(revision) FROM"
            + " reviews WHERE result_id=r.id)";
    if (q.containsKey("review") && !q.get("review").isBlank()) {
      where +=
          q.get("review").equals("confirmed")
              ? " AND v.confirmed=TRUE"
              : " AND (v.confirmed IS NULL OR v.confirmed=FALSE)";
    }
    if (q.containsKey("class_id") && !q.get("class_id").isBlank()) {
      int c = Integer.parseInt(q.get("class_id"));
      require(c >= 0 && c < 10, 400, "类别无效");
      where += " AND JSON_CONTAINS(COALESCE(v.detections,r.detections),JSON_OBJECT('class_id',?))";
      params.add(c);
    }
    long total =
        s.db.queryForObject("SELECT COUNT(*)" + joins + where, Long.class, params.toArray());
    int page = Math.max(1, Integer.parseInt(q.getOrDefault("page", "1"))),
        size = Math.max(1, Math.min(100, Integer.parseInt(q.getOrDefault("size", "20"))));
    params.add(size);
    params.add((long) (page - 1) * size);
    var rows =
        s.db.queryForList(
            "SELECT t.*,i.original_name,i.survey_id,r.id"
                + " result_id,r.provenance,v.revision,v.confirmed"
                + joins
                + where
                + " ORDER BY t.created_at DESC,t.id LIMIT ? OFFSET ?",
            params.toArray());
    return Map.of("items", rows, "total", total, "page", page, "size", size);
  }

  @GetMapping("/results/{id}")
  Map<String, Object> result(HttpServletRequest r, @PathVariable String id) {
    return s.result(id, uid(r));
  }

  @PostMapping("/results/{id}/reviews")
  Map<String, Object> review(
      HttpServletRequest r, @PathVariable String id, @RequestBody Map<String, Object> b) {
    return s.tx.execute(
        tx -> {
          var result = s.result(id, uid(r));
          s.db.queryForList("SELECT id FROM tasks WHERE id=? FOR UPDATE", result.get("task_id"));
          int current =
              s.db.queryForObject(
                  "SELECT COALESCE(MAX(revision),0) FROM reviews WHERE result_id=?",
                  Integer.class,
                  id);
          require(
              b.get("base_revision") instanceof Number
                  && ((Number) b.get("base_revision")).intValue() == current,
              409,
              "复核已被修改，请重新加载");
          var boxes =
              s.validateBoxes(
                  b.get("detections"),
                  ((Number) result.get("width")).intValue(),
                  ((Number) result.get("height")).intValue());
          var originals = new HashMap<String, Map<String, Object>>();
          for (var original : (List<Map<String, Object>>) result.get("detections"))
            originals.put(original.get("id").toString(), original);
          var ids = new HashSet<String>();
          for (var box : boxes) {
            require(ids.add(box.get("id").toString()), 400, "目标编号重复");
            var original = originals.get(box.get("id").toString());
            if (original == null) {
              box.put("source", "manual");
              box.put("confidence", null);
            } else {
              box.put("source", "model");
              box.put("confidence", original.get("confidence"));
            }
          }
          s.db.update(
              "INSERT INTO reviews(id,result_id,reviewer_id,revision,detections,confirmed)"
                  + " VALUES(?,?,?,?,?,?)",
              id(),
              id,
              uid(r),
              current + 1,
              json(boxes),
              Boolean.TRUE.equals(b.get("confirmed")));
          return s.result(id, uid(r));
        });
  }

  @GetMapping("/surveys/{id}/stats")
  Map<String, Object> stats(
      HttpServletRequest r,
      @PathVariable String id,
      @RequestParam(defaultValue = "original") String scope,
      @RequestParam(defaultValue = "false") boolean include_diver) {
    s.ownSurvey(id, uid(r));
    require(Set.of("original", "reviewed").contains(scope), 400, "统计范围无效");
    var rows =
        s.db.queryForList(
            "SELECT r.detections,v.detections"
                + " reviewed,v.confirmed,t.image_id,t.model_id,r.provenance FROM results r JOIN"
                + " tasks t ON t.id=r.task_id JOIN images i ON i.id=t.image_id LEFT JOIN reviews v"
                + " ON v.result_id=r.id AND v.revision=(SELECT MAX(revision) FROM reviews WHERE"
                + " result_id=r.id) WHERE i.survey_id=? AND t.user_id=?",
            id,
            uid(r));
    long[] counts = new long[10];
    int reviewed = 0, fixture = 0;
    var perImage = new LinkedHashMap<String, Long>();
    for (var row : rows) {
      if (Boolean.TRUE.equals(row.get("confirmed"))) reviewed++;
      if ("fixture".equals(row.get("provenance"))) fixture++;
      Object selected = scope.equals("original") ? row.get("detections") : row.get("reviewed");
      if (selected == null) continue;
      long count = 0;
      for (var b : boxes(selected)) {
        int c = ((Number) b.get("class_id")).intValue();
        if (c == 6 && !include_diver) continue;
        counts[c]++;
        count++;
      }
      perImage.merge(row.get("image_id").toString(), count, Long::sum);
    }
    var classes = new ArrayList<Map<String, Object>>();
    for (int i = 0; i < 10; i++)
      classes.add(Map.of("class_id", i, "name", ZH.get(i), "count", counts[i]));
    var statuses =
        s.db.queryForList(
            "SELECT t.status,COUNT(*) count FROM tasks t JOIN images i ON i.id=t.image_id WHERE"
                + " i.survey_id=? AND t.user_id=? GROUP BY t.status",
            id,
            uid(r));
    return Map.of(
        "scope",
        scope,
        "note",
        "按结果记录累计；同图双模型会重复计数，不代表独立个体普查。复核范围仅计已有复核版本的结果。",
        "include_diver",
        include_diver,
        "classes",
        classes,
        "per_image",
        perImage,
        "results",
        rows.size(),
        "confirmed",
        reviewed,
        "fixture_results",
        fixture,
        "tasks",
        statuses);
  }

  @GetMapping("/surveys/{id}/export")
  ResponseEntity<org.springframework.core.io.Resource> export(
      HttpServletRequest r,
      @PathVariable String id,
      @RequestParam(defaultValue = "original") String scope,
      @RequestParam(defaultValue = "") String result_id)
      throws IOException {
    s.ownSurvey(id, uid(r));
    require(Set.of("original", "reviewed").contains(scope), 400, "导出范围无效");
    var ids =
        s.db.queryForList(
            "SELECT r.id FROM results r JOIN tasks t ON t.id=r.task_id JOIN images i ON"
                + " i.id=t.image_id WHERE i.survey_id=? AND t.user_id=? ORDER BY r.id",
            String.class,
            id,
            uid(r));
    if (!result_id.isBlank()) {
      var chosen = s.result(result_id, uid(r));
      require(id.equals(chosen.get("survey_id")), 404, "结果不属于当前调查");
      ids = new ArrayList<>(List.of(result_id));
    }
    require(ids.size() <= 500, 400, "一次最多导出 500 个结果，请分调查导出");
    Path exportDir = s.files.resolve("exports");
    Files.createDirectories(exportDir);
    Path archive = exportDir.resolve(id + "-" + id() + ".zip");
    StringBuilder csv =
        new StringBuilder(
            "\ufeffsurvey_id,image_id,result_id,model_id,weight_version,scope,revision,provenance,class_id,class_name,confidence,x1,y1,x2,y2,source\n");
    var manifest = new ArrayList<Map<String, Object>>();
    try (var zip = new ZipOutputStream(Files.newOutputStream(archive), StandardCharsets.UTF_8)) {
      for (String rid : ids) {
        var result = s.result(rid, uid(r));
        var review = (Map<?, ?>) result.get("review");
        if (scope.equals("reviewed") && review == null) continue;
        var selected =
            (List<Map<String, Object>>)
                (scope.equals("reviewed") ? review.get("detections") : result.get("detections"));
        var record = new LinkedHashMap<String, Object>();
        record.put("result", result);
        record.put("survey", s.ownSurvey(id, uid(r)));
        record.put("scope", scope);
        record.put("exported_detections", selected);
        manifest.add(record);
        var im = s.ownImage(result.get("image_id").toString(), uid(r));
        BufferedImage image =
            ImageIO.read(s.files.resolve(im.get("storage_name").toString()).toFile());
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(21, 195, 174));
        g.setStroke(new BasicStroke(Math.max(2, image.getWidth() / 400f)));
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.max(14, image.getWidth() / 55)));
        for (var b : selected) {
          var xy = (List<?>) b.get("xyxy");
          double x1 = number(xy.get(0)),
              y1 = number(xy.get(1)),
              x2 = number(xy.get(2)),
              y2 = number(xy.get(3));
          g.drawRect((int) x1, (int) y1, (int) (x2 - x1), (int) (y2 - y1));
          g.drawString(
              EN.get(((Number) b.get("class_id")).intValue()),
              (int) x1,
              Math.max(16, (int) y1 - 5));
          var values =
              List.of(
                  id,
                  result.get("image_id"),
                  rid,
                  result.get("model_id"),
                  result.get("weight_version"),
                  scope,
                  review == null ? 0 : review.get("revision"),
                  result.get("provenance"),
                  b.get("class_id"),
                  b.get("class_name"),
                  Objects.toString(b.get("confidence"), ""),
                  x1,
                  y1,
                  x2,
                  y2,
                  b.get("source"));
          csv.append(
                  values.stream()
                      .map(v -> "\"" + v.toString().replace("\"", "\"\"") + "\"")
                      .collect(java.util.stream.Collectors.joining(",")))
              .append('\n');
        }
        g.dispose();
        zip.putNextEntry(new ZipEntry(rid + ".png"));
        ImageIO.write(image, "png", zip);
        zip.closeEntry();
      }
      zip.putNextEntry(new ZipEntry("details.csv"));
      zip.write(csv.toString().getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
      zip.putNextEntry(new ZipEntry("manifest.json"));
      zip.write(
          json(Map.of(
                  "schema_version",
                  1,
                  "survey_id",
                  id,
                  "scope",
                  scope,
                  "created_at",
                  java.time.Instant.now().toString(),
                  "records",
                  manifest))
              .getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    } catch (Exception error) {
      Files.deleteIfExists(archive);
      throw error;
    }
    return ResponseEntity.ok()
        .header("Content-Disposition", "attachment; filename=survey-" + id + ".zip")
        .contentType(MediaType.APPLICATION_OCTET_STREAM)
        .body(new org.springframework.core.io.FileSystemResource(archive));
  }
}
