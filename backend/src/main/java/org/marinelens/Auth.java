package org.marinelens;

import static org.marinelens.Support.*;

import jakarta.servlet.http.*;
import java.time.*;
import java.util.*;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.HandlerMethod;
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
    var users =
        db.queryForList(
            "SELECT u.id,u.username,u.account_role FROM sessions s JOIN users u ON u.id=s.user_id"
                + " WHERE s.token_hash=? AND s.expires_at>UTC_TIMESTAMP() AND u.enabled=TRUE",
            hash(token.substring(7)));
    require(!users.isEmpty(), 401, "登录已失效");
    var user = users.get(0);
    if (h instanceof HandlerMethod handler
        && (AnnotatedElementUtils.hasAnnotation(handler.getBeanType(), AdminOnly.class)
            || handler.hasMethodAnnotation(AdminOnly.class)))
      require("ADMIN".equals(user.get("account_role")), 403, "需要管理员权限");
    r.setAttribute("uid", user.get("id"));
    r.setAttribute("username", user.get("username"));
    r.setAttribute("role", user.get("account_role"));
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
    String user = Objects.toString(b.get("username"), "").strip(), pass = b.get("password");
    require(validUsername(user) && validPassword(pass), 400, "用户名需 3–40 字，密码需 8–128 字");
    String id = id();
    db.update(
        "INSERT INTO users(id,username,password_hash) VALUES(?,?,?)", id, user, newPassword(pass));
    return Map.of("id", id, "username", user);
  }

  @PostMapping("/login")
  Map<String, Object> login(@RequestBody Map<String, String> b) {
    String pass = b.get("password");
    var rows =
        db.queryForList(
            "SELECT id,username,password_hash,account_role FROM users WHERE username=? AND"
                + " enabled=TRUE",
            b.getOrDefault("username", ""));
    require(
        !rows.isEmpty()
            && validPassword(pass)
            && verify(pass, rows.get(0).get("password_hash").toString()),
        401,
        "用户名或密码错误");
    var user = rows.get(0);
    String token = id() + id();
    int created =
        db.update(
            "INSERT INTO sessions(token_hash,user_id,expires_at) SELECT ?,id,? FROM users"
                + " WHERE id=? AND enabled=TRUE AND password_hash=?",
            hash(token),
            java.sql.Timestamp.from(Instant.now().plus(Duration.ofDays(1))),
            user.get("id"),
            user.get("password_hash"));
    require(created == 1, 401, "用户名或密码错误");
    return Map.of(
        "token",
        token,
        "username",
        user.get("username"),
        "user_id",
        user.get("id"),
        "role",
        user.get("account_role"));
  }

  @GetMapping("/me")
  Map<String, Object> me(HttpServletRequest request) {
    return Map.of(
        "user_id",
        uid(request),
        "username",
        request.getAttribute("username"),
        "role",
        request.getAttribute("role"));
  }

  @PostMapping("/logout")
  Map<String, Object> logout(HttpServletRequest r) {
    db.update(
        "DELETE FROM sessions WHERE token_hash=?", hash(r.getHeader("Authorization").substring(7)));
    return Map.of("ok", true);
  }
}
