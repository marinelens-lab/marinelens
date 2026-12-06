package org.marinelens;

import static org.marinelens.Support.*;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.web.bind.annotation.*;

@RestController
@AdminOnly
@RequestMapping("/api/admin")
class AdminApi implements ApplicationRunner {
  private final Store s;
  private final String adminUsername;
  private final String adminPassword;

  AdminApi(
      Store s,
      @Value("${app.admin-username}") String adminUsername,
      @Value("${app.admin-password}") String adminPassword) {
    this.s = s;
    this.adminUsername = adminUsername.strip();
    this.adminPassword = adminPassword;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (adminUsername.isEmpty() && adminPassword.isEmpty()) return;
    require(validUsername(adminUsername) && validPassword(adminPassword), 500,
        "管理员初始化需要有效的用户名和密码");
    var rows = s.db.queryForList("SELECT account_role FROM users WHERE username=?", String.class,
        adminUsername);
    if (!rows.isEmpty()) {
      require("ADMIN".equals(rows.get(0)), 500, "管理员用户名已被普通账号使用");
      return;
    }
    s.db.update(
        "INSERT INTO users(id,username,password_hash,account_role) VALUES(?,?,?,'ADMIN')",
        id(), adminUsername, newPassword(adminPassword));
  }

  @GetMapping("/users")
  List<Map<String, Object>> users() {
    return s.db.queryForList("SELECT id,username,account_role,enabled,created_at,closed_at FROM users"
        + " ORDER BY created_at DESC,id");
  }

  record PublicContact(String phone, String wechat, String qq, String note) {}

  @GetMapping("/contact")
  PublicContact contact(HttpServletRequest request) {
    var rows = s.db.query("SELECT phone,wechat,qq,note FROM admin_contacts WHERE user_id=?",
        (row, index) -> new PublicContact(row.getString("phone"), row.getString("wechat"),
            row.getString("qq"), row.getString("note")), uid(request));
    return rows.isEmpty() ? new PublicContact("", "", "", "") : rows.get(0);
  }

  @PutMapping("/contact")
  PublicContact updateContact(HttpServletRequest request, @RequestBody PublicContact contact) {
    var published = new PublicContact(phoneNumber(contact.phone()), fieldText(contact.wechat(), 40, "微信号"),
        qqNumber(contact.qq()), fieldText(contact.note(), 200, "联系说明"));
    s.db.update("""
        INSERT INTO admin_contacts(user_id,phone,wechat,qq,note) VALUES(?,?,?,?,?) AS incoming
        ON DUPLICATE KEY UPDATE phone=incoming.phone,wechat=incoming.wechat,qq=incoming.qq,note=incoming.note
        """, uid(request), published.phone(), published.wechat(), published.qq(), published.note());
    return published;
  }

  @PatchMapping("/users/{id}/status")
  Map<String, Object> userStatus(@PathVariable String id, @RequestBody Map<String, Object> body) {
    boolean enabled = booleanField(body, "enabled");
    s.tx.executeWithoutResult(tx -> {
      lockOrdinaryUser(id);
      s.db.update("UPDATE users SET enabled=? WHERE id=?", enabled, id);
      if (!enabled) s.db.update("DELETE FROM sessions WHERE user_id=?", id);
    });
    return Map.of("ok", true);
  }

  @PutMapping("/users/{id}/password")
  Map<String, Object> resetPassword(@PathVariable String id, @RequestBody Map<String, String> body) {
    String password = body.get("password");
    require(validPassword(password), 400, "密码需 8–128 字");
    String hash = newPassword(password);
    s.tx.executeWithoutResult(tx -> {
      lockOrdinaryUser(id);
      s.db.update("UPDATE users SET password_hash=? WHERE id=?", hash, id);
      s.db.update("DELETE FROM sessions WHERE user_id=?", id);
    });
    return Map.of("ok", true);
  }

  @GetMapping("/models")
  List<Map<String, Object>> models() {
    return s.db.queryForList("SELECT * FROM models WHERE adapter IN ('YOLO','RTDETR') ORDER BY id");
  }

  @PostMapping("/models")
  Map<String, Object> createModel(@RequestBody Map<String, String> body) {
    String modelId = text(body, "id", 60);
    require(modelId.matches("[a-z0-9][a-z0-9_.-]{0,59}") && !modelId.startsWith("fixture-"),
        400, "模型编号需以小写字母或数字开头，可包含下划线、点和连字符");
    String adapter = text(body, "adapter", 30);
    require(Set.of("YOLO", "RTDETR").contains(adapter), 400, "请选择 YOLO 或 RT-DETR 适配器");
    var model = ModelFields.read(body, adapter);
    s.db.update(
        "INSERT INTO models(id,name,family,scale,adapter,source_url,init_weight,description)"
            + " VALUES(?,?,?,?,?,?,?,?)",
        modelId, model.name(), model.family(), model.scale(), adapter, model.sourceUrl(),
        model.initWeight(), model.description());
    return Map.of("id", modelId);
  }

  @PutMapping("/models/{id}")
  Map<String, Object> updateModel(@PathVariable String id, @RequestBody Map<String, String> body) {
    String adapter = managedAdapter(id);
    require(!body.containsKey("adapter") || adapter.equals(body.get("adapter")), 400,
        "已登记模型的适配器不能修改");
    var model = ModelFields.read(body, adapter);
    s.db.update("UPDATE models SET name=?,family=?,scale=?,source_url=?,init_weight=?,description=?"
            + " WHERE id=?",
        model.name(), model.family(), model.scale(), model.sourceUrl(), model.initWeight(),
        model.description(), id);
    return Map.of("id", id);
  }

  @PatchMapping("/models/{id}/status")
  Map<String, Object> modelStatus(@PathVariable String id, @RequestBody Map<String, Object> body) {
    boolean active = booleanField(body, "active");
    managedAdapter(id);
    s.db.update("UPDATE models SET active=? WHERE id=?", active, id);
    return Map.of("ok", true);
  }

  private void lockOrdinaryUser(String id) {
    var rows = s.db.queryForList("SELECT account_role,closed_at FROM users WHERE id=? FOR UPDATE", id);
    require(!rows.isEmpty(), 404, "账号不存在");
    var account = rows.get(0);
    require("USER".equals(account.get("account_role")), 409, "只能管理普通账号");
    require(account.get("closed_at") == null, 409, "账号已注销");
  }

  private String managedAdapter(String id) {
    var adapters = s.db.queryForList(
        "SELECT adapter FROM models WHERE id=? AND adapter IN ('YOLO','RTDETR')", String.class, id);
    require(!adapters.isEmpty(), 404, "模型不存在");
    return adapters.get(0);
  }

  private static boolean booleanField(Map<String, Object> body, String key) {
    var value = body.get(key);
    require(value instanceof Boolean, 400, "状态值无效");
    return (Boolean) value;
  }

  private static String text(Map<String, String> body, String key, int limit) {
    String value = Objects.toString(body.get(key), "").strip();
    require(value.length() <= limit, 400, "模型字段超出长度限制");
    return value;
  }

  private record ModelFields(String name, String family, String scale, String sourceUrl,
                             String initWeight, String description) {
    static ModelFields read(Map<String, String> body, String adapter) {
      String name = text(body, "name", 80);
      require(!name.isEmpty(), 400, "请填写模型名称");
      String source = text(body, "source_url", 300);
      if (!source.isEmpty()) {
        URI uri = URI.create(source);
        String scheme = Objects.toString(uri.getScheme(), "");
        require(("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
            && uri.getHost() != null && uri.getUserInfo() == null, 400, "实现来源需填写 HTTP 或 HTTPS 链接");
      }
      String family = text(body, "family", 40);
      return new ModelFields(name, family.isEmpty() ? ("RTDETR".equals(adapter) ? "RT-DETR" : adapter) : family,
          text(body, "scale", 20), source, text(body, "init_weight", 80), text(body, "description", 2000));
    }
  }
}
