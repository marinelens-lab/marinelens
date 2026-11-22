package org.marinelens;

import static org.marinelens.Support.*;

import jakarta.servlet.http.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.*;
import org.springframework.web.servlet.config.annotation.*;

@Component
class Auth implements HandlerInterceptor, WebMvcConfigurer {
  private final JdbcTemplate db;

  Auth(JdbcTemplate db) {
    this.db = db;
  }

  public void addInterceptors(InterceptorRegistry r) {
    r.addInterceptor(this)
        .addPathPatterns("/api/**")
        .excludePathPatterns(
            "/api/auth/login",
            "/api/auth/register",
            "/api/health",
            "/api/import",
            "/api/weights/import");
  }

  public boolean preHandle(HttpServletRequest r, HttpServletResponse s, Object h) {
    String token = r.getHeader("Authorization");
    require(token != null && token.startsWith("Bearer "), 401, "请先登录");
    List<String> users =
        db.queryForList(
            "SELECT user_id FROM sessions WHERE token_hash=? AND expires_at>UTC_TIMESTAMP()",
            String.class,
            hash(token.substring(7)));
    require(!users.isEmpty(), 401, "登录已失效");
    r.setAttribute("uid", users.get(0));
    return true;
  }
}

@RestController
@RequestMapping("/api/auth")
class AuthApi {
  private final JdbcTemplate db;

  AuthApi(JdbcTemplate db) {
    this.db = db;
  }

  @PostMapping("/register")
  Map<String, Object> register(@RequestBody Map<String, String> b) {
    String user = b.getOrDefault("username", "").strip(), pass = b.getOrDefault("password", "");
    require(
        user.matches("[\\p{L}\\p{N}_-]{3,40}") && pass.length() >= 8 && pass.length() <= 128,
        400,
        "用户名需 3–40 字，密码需 8–128 字");
    String id = id();
    db.update(
        "INSERT INTO users(id,username,password_hash) VALUES(?,?,?)", id, user, newPassword(pass));
    return Map.of("id", id, "username", user);
  }

  @PostMapping("/login")
  Map<String, Object> login(@RequestBody Map<String, String> b) {
    var rows =
        db.queryForList("SELECT * FROM users WHERE username=?", b.getOrDefault("username", ""));
    require(
        !rows.isEmpty()
            && verify(b.getOrDefault("password", ""), rows.get(0).get("password_hash").toString()),
        401,
        "用户名或密码错误");
    var user = rows.get(0);
    String token = id() + id();
    db.update(
        "INSERT INTO sessions VALUES(?,?,?)",
        hash(token),
        user.get("id"),
        java.sql.Timestamp.from(Instant.now().plus(Duration.ofDays(1))));
    return Map.of("token", token, "username", user.get("username"), "user_id", user.get("id"));
  }

  @PostMapping("/logout")
  Map<String, Object> logout(HttpServletRequest r) {
    db.update(
        "DELETE FROM sessions WHERE token_hash=?", hash(r.getHeader("Authorization").substring(7)));
    return Map.of("ok", true);
  }
}
