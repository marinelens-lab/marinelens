package org.marinelens;

import static org.marinelens.Support.*;

import jakarta.servlet.http.*;
import java.time.*;
import java.util.*;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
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
            "/api/auth/login-request-status",
            "/api/auth/register",
            "/api/auth/registration-code",
            "/api/auth/password-reset-code",
            "/api/auth/password-reset-verify",
            "/api/auth/reset-password",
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
  private static final int REQUEST_SECONDS = 60;
  private static final int CLAIM_SECONDS = 30;
  private final JdbcTemplate db;
  private final EmailVerification emails;
  private final TransactionTemplate tx;

  AuthApi(JdbcTemplate db, EmailVerification emails, TransactionTemplate tx) {
    this.db = db;
    this.emails = emails;
    this.tx = tx;
  }

  @PostMapping("/registration-code")
  ResponseEntity<Map<String, Object>> registrationCode(
      HttpServletRequest request,
      @RequestBody Map<String, String> body,
      @RequestHeader(name = "X-Email-Test", defaultValue = "false") boolean testOnly) {
    var result = emails.sendCode(body.get("email"), request.getRemoteAddr(), null, testOnly);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
  }

  @PostMapping({"/password-reset-code", "/change-password/email-code"})
  ResponseEntity<Map<String, Object>> passwordResetCode(
      HttpServletRequest request,
      @RequestBody Map<String, String> body,
      @RequestHeader(name = "X-Email-Test", defaultValue = "false") boolean testOnly) {
    var result = emails.sendPasswordResetCode(body.get("email"), request.getRemoteAddr(), uid(request), testOnly);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
  }

  @PostMapping({"/password-reset-verify", "/change-password/email-verify"})
  ResponseEntity<Map<String, String>> verifyPasswordReset(
      HttpServletRequest request, @RequestBody Map<String, String> body) {
    String token = emails.verifyPasswordResetCode(body.get("email"), body.get("code"), uid(request));
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("reset_token", token));
  }

  @PostMapping({"/reset-password", "/change-password/with-email"})
  Map<String, Boolean> resetPassword(HttpServletRequest request, @RequestBody Map<String, String> body) {
    String password = body.get("password");
    require(validPassword(password), 400, "新密码需 8–128 字");
    emails.withPasswordResetToken(body.get("email"), body.get("reset_token"), uid(request), accountId -> {
      db.update("UPDATE users SET password_hash=? WHERE id=?", newPassword(password), accountId);
      revokeSessions(db, accountId);
    });
    return Map.of("ok", true);
  }

  @PostMapping("/register")
  Map<String, Object> register(@RequestBody Map<String, String> b) {
    String user = Objects.toString(b.get("username"), "").strip(), pass = b.get("password");
    require(validUsername(user) && validPassword(pass), 400, "用户名需 3–40 字，密码需 8–128 字");
    String id = id();
    try {
      emails.withVerifiedEmail(b.get("email"), b.get("code"), null, email -> db.update(
          "INSERT INTO users(id,username,password_hash,bound_email) VALUES(?,?,?,?)",
          id, user, newPassword(pass), email));
    } catch (DuplicateKeyException e) {
      throw new ApiError(409, "该用户名已被使用");
    }
    return Map.of("id", id, "username", user);
  }

  @PostMapping("/login")
  ResponseEntity<Map<String, Object>> login(@RequestBody Map<String, String> b) {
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
    var authenticated = rows.get(0);
    String userId = authenticated.get("id").toString();
    return tx.execute(status -> {
      var user = lockAccount(userId);
      require(user != null && user.get("password_hash").equals(authenticated.get("password_hash")),
          401, "用户名或密码错误");
      String active = activeSession(userId);
      var request = activeRequest(userId);
      if (active == null) {
        require(request == null || !request.status().equals("APPROVED"), 409, "已有获准的登录申请，请稍后重试");
        revokeSessions(db, userId);
        String token = id() + id();
        issueSession(userId, token);
        return loggedIn(user, token);
      }
      require(request == null || !request.status().equals("PENDING") || !active.equals(request.sessionHash()),
          409, "已有登录申请待确认，请稍后重试");
      String requestToken = id() + id();
      db.update("DELETE FROM login_requests WHERE user_id=?", userId);
      db.update(
          "INSERT INTO login_requests(user_id,request_hash,session_hash,request_status,expires_at)"
              + " VALUES(?,?,?,'PENDING',?)",
          userId, hash(requestToken), active, java.sql.Timestamp.from(Instant.now().plusSeconds(REQUEST_SECONDS)));
      return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
          .body(Map.of("status", "pending", "request_token", requestToken));
    });
  }

  @GetMapping("/login-request")
  ResponseEntity<Map<String, String>> loginRequest(HttpServletRequest request) {
    var pending = activeRequest(uid(request));
    boolean matches = pending != null && pending.status().equals("PENDING")
        && pending.sessionHash().equals(sessionHash(request));
    return ResponseEntity.ok().cacheControl(CacheControl.noStore())
        .body(matches ? Map.of("request_id", pending.id()) : Map.of());
  }

  record LoginDecision(String request_id, Boolean allow) {}

  @PostMapping("/login-request/decision")
  Map<String, Boolean> decideLogin(HttpServletRequest request, @RequestBody LoginDecision decision) {
    require(decision.request_id() != null && decision.allow() != null, 400, "请选择允许或拒绝");
    String userId = uid(request), current = sessionHash(request);
    tx.executeWithoutResult(status -> {
      require(lockAccount(userId) != null && current.equals(activeSession(userId)), 401, "登录已失效");
      var pending = activeRequest(userId);
      require(pending != null && pending.status().equals("PENDING")
          && pending.id().equals(decision.request_id()) && current.equals(pending.sessionHash()),
          409, "这条登录申请已失效");
      if (decision.allow()) {
        db.update("DELETE FROM sessions WHERE token_hash=?", current);
        db.update("UPDATE login_requests SET request_status='APPROVED', expires_at=? WHERE user_id=?",
            java.sql.Timestamp.from(Instant.now().plusSeconds(CLAIM_SECONDS)), userId);
      } else {
        db.update("UPDATE login_requests SET request_status='REJECTED' WHERE user_id=?", userId);
      }
    });
    return Map.of("ok", true);
  }

  @PostMapping("/login-request-status")
  ResponseEntity<Map<String, Object>> checkLoginRequest(@RequestBody Map<String, String> body) {
    String requestToken = body.get("request_token");
    String failure = "登录失败：对方未确认，或申请已超时";
    require(requestToken != null && requestToken.matches("[a-f0-9-]{72}"), 409, failure);
    String requestId = hash(requestToken);
    var matches = db.queryForList(
        "SELECT user_id FROM login_requests WHERE request_hash=?", String.class, requestId);
    require(!matches.isEmpty(), 409, failure);
    String userId = matches.get(0);
    return tx.execute(status -> {
      var user = lockAccount(userId);
      var pending = activeRequest(userId);
      require(user != null && pending != null && pending.id().equals(requestId), 409, failure);
      require(!pending.status().equals("REJECTED"), 409, "登录失败：已登录的一方拒绝了请求");
      String active = activeSession(userId);
      if (pending.status().equals("PENDING")) {
        require(pending.sessionHash().equals(active), 409, failure);
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(Map.of("status", "pending"));
      }
      String token = hash("approved-login:" + requestToken);
      if (active == null) {
        db.update("DELETE FROM sessions WHERE user_id=?", userId);
        issueSession(userId, token);
      } else {
        require(active.equals(hash(token)), 409, failure);
      }
      return loggedIn(user, token);
    });
  }

  private record LoginRequest(String id, String sessionHash, String status) {}

  private LoginRequest activeRequest(String userId) {
    var rows = db.query(
        "SELECT request_hash,session_hash,request_status FROM login_requests"
            + " WHERE user_id=? AND expires_at>UTC_TIMESTAMP(6)",
        (row, index) -> new LoginRequest(row.getString(1), row.getString(2), row.getString(3)), userId);
    return rows.isEmpty() ? null : rows.get(0);
  }

  private String activeSession(String userId) {
    var rows = db.queryForList(
        "SELECT token_hash FROM sessions WHERE user_id=? AND expires_at>UTC_TIMESTAMP()", String.class, userId);
    return rows.isEmpty() ? null : rows.get(0);
  }

  private Map<String, Object> lockAccount(String userId) {
    var rows = db.queryForList(
        "SELECT id,username,password_hash,account_role FROM users WHERE id=? AND enabled=TRUE FOR UPDATE", userId);
    return rows.isEmpty() ? null : rows.get(0);
  }

  private void issueSession(String userId, String token) {
    db.update("INSERT INTO sessions(token_hash,user_id,expires_at) VALUES(?,?,?)",
        hash(token), userId, java.sql.Timestamp.from(Instant.now().plus(Duration.ofDays(1))));
  }

  private static ResponseEntity<Map<String, Object>> loggedIn(Map<String, Object> user, String token) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
        "token", token, "username", user.get("username"), "user_id", user.get("id"), "role", user.get("account_role")));
  }

  private static String sessionHash(HttpServletRequest request) {
    return hash(request.getHeader("Authorization").substring(7));
  }

  static void revokeSessions(JdbcTemplate db, String userId) {
    db.update("DELETE FROM sessions WHERE user_id=?", userId);
    db.update("DELETE FROM login_requests WHERE user_id=?", userId);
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
    String userId = uid(r);
    tx.executeWithoutResult(status -> {
      if (lockAccount(userId) != null
          && db.update("DELETE FROM sessions WHERE token_hash=?", sessionHash(r)) != 0) {
        db.update("DELETE FROM login_requests WHERE user_id=?", userId);
      }
    });
    return Map.of("ok", true);
  }

  @PostMapping("/change-password")
  Map<String, Boolean> changePassword(HttpServletRequest request, @RequestBody Map<String, String> body) {
    String currentPassword = body.get("current_password"), password = body.get("password");
    require(validPassword(currentPassword), 400, "请输入原密码");
    require(validPassword(password), 400, "新密码需 8–128 字");
    String accountId = uid(request);
    String current = sessionHash(request);
    tx.executeWithoutResult(status -> {
      var credentials = db.queryForList("""
          SELECT password_hash FROM users WHERE id=? AND enabled=TRUE FOR UPDATE
          """, String.class, accountId);
      require(!credentials.isEmpty(), 401, "登录已失效");
      require(current.equals(activeSession(accountId)), 401, "登录已失效");
      require(verify(currentPassword, credentials.get(0)), 400, "原密码不正确");
      require(!currentPassword.equals(password), 400, "新密码需与原密码不同");
      db.update("UPDATE users SET password_hash=? WHERE id=?", newPassword(password), accountId);
      db.update("DELETE FROM login_requests WHERE user_id=?", accountId);
    });
    return Map.of("ok", true);
  }

  @PostMapping("/close-account")
  Map<String, Boolean> closeAccount(HttpServletRequest request, @RequestBody Map<String, String> body) {
    String userId = uid(request), password = body.get("password");
    require(validPassword(password), 400, "请输入当前密码");
    tx.executeWithoutResult(status -> {
      var rows = db.queryForList("""
          SELECT account_role,password_hash FROM users WHERE id=? AND enabled=TRUE FOR UPDATE
          """, userId);
      require(!rows.isEmpty(), 401, "登录已失效");
      require(sessionHash(request).equals(activeSession(userId)), 401, "登录已失效");
      var account = rows.get(0);
      require("USER".equals(account.get("account_role")), 403, "仅普通用户可以自助注销");
      require(verify(password, account.get("password_hash").toString()), 400, "当前密码不正确");
      db.update("UPDATE users SET enabled=FALSE,closed_at=CURRENT_TIMESTAMP(6),bound_email=NULL WHERE id=?",
          userId);
      revokeSessions(db, userId);
    });
    return Map.of("ok", true);
  }
}
