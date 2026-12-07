package org.marinelens;

import static org.marinelens.Support.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class EmailVerification {
  private static final Logger LOG = LoggerFactory.getLogger(EmailVerification.class);
  private static final Pattern EMAIL = Pattern.compile(
      "[a-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[a-z0-9!#$%&'*+/=?^_`{|}~-]+)*"
          + "@[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+",
      Pattern.CASE_INSENSITIVE);
  private static final int CODE_SECONDS = 300, RESEND_SECONDS = 60, MAX_ATTEMPTS = 5;
  private static final int RESET_TOKEN_SECONDS = 300;
  private static final Pattern RESET_TOKEN = Pattern.compile("[0-9a-f]{64}");
  private static final SecureRandom RANDOM = new SecureRandom();

  private final JdbcTemplate db;
  private final TransactionTemplate tx;
  private final VerificationEmail mail;
  private final TaskExecutor mailTasks;
  private final byte[] codeKey;

  EmailVerification(
      JdbcTemplate db,
      TransactionTemplate tx,
      VerificationEmail mail,
      @Qualifier("applicationTaskExecutor") TaskExecutor mailTasks,
      @Value("${spring.mail.password}") String smtpPassword) {
    this.db = db;
    this.tx = tx;
    this.mail = mail;
    this.mailTasks = mailTasks;
    codeKey = smtpPassword.isBlank() || mail.testMode()
        ? RANDOM.generateSeed(32)
        : hmacSha256(smtpPassword.getBytes(StandardCharsets.UTF_8), "marinelens-email-verification");
  }

  static String normalizeEmail(String value) {
    String email = fieldText(value, 254, "邮箱");
    require(EMAIL.matcher(email).matches() && email.indexOf('@') <= 64, 400, "请输入有效的邮箱地址");
    return email.toLowerCase(Locale.ROOT);
  }

  Map<String, Object> sendCode(
      String rawEmail, String clientAddress, String accountId, boolean testOnly) {
    var issue = reserveCode(rawEmail, clientAddress, accountId, testOnly, Purpose.BINDING);
    return sendReservedCode(issue, testOnly);
  }

  Map<String, Object> sendPasswordResetCode(
      String rawEmail, String clientAddress, String accountId, boolean testOnly) {
    var issue = reserveCode(rawEmail, clientAddress, accountId, testOnly, Purpose.PASSWORD_RESET);
    if (issue.passwordHash() != null) {
      if (testOnly) return sendReservedCode(issue, true);
      queuePasswordResetEmail(issue);
    }
    return Map.of("retry_after_seconds", RESEND_SECONDS);
  }

  private Issue reserveCode(
      String rawEmail, String clientAddress, String accountId, boolean testOnly, Purpose purpose) {
    String email = normalizeEmail(rawEmail);
    String issueId = id();
    return tx.execute(status -> {
      // Serialize requests for the same address and purpose, including the first request.
      db.update("""
          INSERT INTO email_verification_codes(email,purpose,issue_id,issued_at,expires_at)
          VALUES(?,?,?,UTC_TIMESTAMP(6),TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)))
          ON DUPLICATE KEY UPDATE email=email_verification_codes.email
          """, email, purpose.name(), issueId, CODE_SECONDS);
      if (purpose == Purpose.BINDING) requireAvailableEmail(email, accountId);
      mail.requireReady(testOnly);
      ResetAccount reset = purpose == Purpose.PASSWORD_RESET ? resetAccount(email, accountId) : null;
      if (purpose == Purpose.PASSWORD_RESET && accountId != null) {
        require(reset != null, 400, "请使用当前账号的绑定邮箱");
      }
      String recipientId = reset == null ? accountId : reset.id();
      int reserved = db.update("""
          UPDATE email_verification_codes SET issue_id=?,account_id=?,code_hash=NULL,reset_token_hash=NULL,failed_attempts=0,
            issued_at=UTC_TIMESTAMP(6),expires_at=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6))
          WHERE email=? AND purpose=? AND (issue_id=? OR issued_at<=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)))
          """, issueId, recipientId, CODE_SECONDS, email, purpose.name(), issueId, -RESEND_SECONDS);
      require(reserved == 1, 429, "验证码发送过于频繁，请稍后重试");
      reserveSend(hash("email:" + email), 5, 24 * 60 * 60);
      reserveSend(hash("ip:" + clientAddress), 20, 60 * 60);
      return new Issue(email, purpose, issueId, reset == null ? null : reset.passwordHash());
    });
  }

  private void queuePasswordResetEmail(Issue issue) {
    // Keep SMTP failures and delivery time outside the public response.
    try {
      mailTasks.execute(() -> {
        try {
          var current = db.queryForList("""
              SELECT 1 FROM email_verification_codes c JOIN users u ON u.id=c.account_id
              WHERE c.email=? AND c.purpose=? AND c.issue_id=? AND c.expires_at>UTC_TIMESTAMP(6)
                AND u.bound_email=c.email AND u.enabled=TRUE AND u.password_hash=?
              """, Integer.class, issue.email(), issue.purpose().name(), issue.id(), issue.passwordHash());
          if (!current.isEmpty()) sendReservedCode(issue, false);
        } catch (RuntimeException e) {
          LOG.warn("密码重置验证码发送未完成 ({})", e.getClass().getSimpleName());
        }
      });
    } catch (TaskRejectedException e) {
      LOG.warn("密码重置验证码发送任务未能排队");
    }
  }

  private Map<String, Object> sendReservedCode(Issue issue, boolean testOnly) {
    String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
    mail.send(issue.email(), code, issue.purpose() == Purpose.PASSWORD_RESET);
    int activated = db.update("""
        UPDATE email_verification_codes SET code_hash=?,expires_at=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6))
        WHERE email=? AND purpose=? AND issue_id=? AND expires_at>UTC_TIMESTAMP(6)
        """, codeHash(issue.email(), issue.id(), code, issue.passwordHash()), CODE_SECONDS,
        issue.email(), issue.purpose().name(), issue.id());
    require(activated == 1, 503, "本次验证码请求已失效，请重新获取");
    return testOnly ? Map.of("retry_after_seconds", RESEND_SECONDS, "test_code", code)
        : Map.of("retry_after_seconds", RESEND_SECONDS);
  }

  void withVerifiedEmail(
      String rawEmail, String rawCode, String accountId, Consumer<String> saveBinding) {
    String email = normalizeEmail(rawEmail);
    try {
      useCode(email, rawCode, accountId, Purpose.BINDING, ignored -> saveBinding.accept(email));
    } catch (DuplicateKeyException e) {
      requireAvailableEmail(email, accountId);
      throw e;
    }
  }

  String verifyPasswordResetCode(String rawEmail, String rawCode, String accountId) {
    String email = normalizeEmail(rawEmail);
    byte[] secret = new byte[32];
    RANDOM.nextBytes(secret);
    String token = HexFormat.of().formatHex(secret);
    useCode(email, rawCode, accountId, Purpose.PASSWORD_RESET, verified -> db.update("""
        UPDATE email_verification_codes SET reset_token_hash=?,expires_at=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6))
        WHERE email=? AND purpose=?
        """, codeHash(email, verified.issueId(), token, verified.passwordHash()), RESET_TOKEN_SECONDS,
        email, Purpose.PASSWORD_RESET.name()));
    return token;
  }

  void withPasswordResetToken(
      String rawEmail, String token, String accountId, Consumer<String> changePassword) {
    String email = normalizeEmail(rawEmail);
    require(token != null && RESET_TOKEN.matcher(token).matches(), 400, "请先完成邮箱验证");
    tx.executeWithoutResult(status -> {
      var saved = lockCode(email, Purpose.PASSWORD_RESET);
      if (saved == null || !saved.active() || saved.resetTokenHash() == null
          || !belongsToResetAccount(saved.accountId(), accountId)) {
        throw invalidResetToken();
      }
      String passwordHash = lockResetCredential(saved.accountId(), email);
      if (passwordHash == null || !MessageDigest.isEqual(
          saved.resetTokenHash(), codeHash(email, saved.issueId(), token, passwordHash))) {
        throw invalidResetToken();
      }
      changePassword.accept(saved.accountId());
      db.update("UPDATE email_verification_codes SET reset_token_hash=NULL WHERE email=? AND purpose=?",
          email, Purpose.PASSWORD_RESET.name());
    });
  }

  private void useCode(
      String email, String rawCode, String accountId, Purpose purpose, Consumer<VerifiedCode> action) {
    String code = fieldText(rawCode, 6, "验证码");
    require(code.matches("[0-9]{6}"), 400, "请输入 6 位邮箱验证码");
    ApiError invalidCode = tx.execute(status -> {
      var saved = lockCode(email, purpose);
      if (purpose == Purpose.BINDING) requireAvailableEmail(email, accountId);
      if (saved == null || !saved.active() || saved.hash() == null) return inactiveCode();
      boolean matchesAccount = purpose == Purpose.PASSWORD_RESET ? belongsToResetAccount(saved.accountId(), accountId)
          : Objects.equals(saved.accountId(), accountId);
      if (!matchesAccount) return inactiveCode();
      if (saved.attempts() >= MAX_ATTEMPTS) {
        return new ApiError(429, "验证码错误次数过多，请重新获取");
      }
      String passwordHash = null;
      if (purpose == Purpose.PASSWORD_RESET) {
        passwordHash = lockResetCredential(saved.accountId(), email);
        if (passwordHash == null) return inactiveCode();
      }
      if (!MessageDigest.isEqual(saved.hash(), codeHash(email, saved.issueId(), code, passwordHash))) {
        db.update("""
            UPDATE email_verification_codes SET failed_attempts=failed_attempts+1 WHERE email=? AND purpose=?
            """, email, purpose.name());
        // Return the validation error so the transaction commits the failed attempt.
        return new ApiError(400, "验证码错误");
      }
      action.accept(new VerifiedCode(saved.issueId(), passwordHash));
      db.update("UPDATE email_verification_codes SET code_hash=NULL WHERE email=? AND purpose=?",
          email, purpose.name());
      return null;
    });
    if (invalidCode != null) throw invalidCode;
  }

  @Scheduled(fixedDelay = 3_600_000)
  void removeExpiredCodesAndLimits() {
    db.update("DELETE FROM email_verification_codes WHERE expires_at<=UTC_TIMESTAMP(6)");
    db.update("DELETE FROM email_verification_send_limits WHERE resets_at<=UTC_TIMESTAMP(6)");
  }

  private void reserveSend(String key, int limit, int windowSeconds) {
    db.update("""
        INSERT INTO email_verification_send_limits(rate_key,resets_at,send_count)
        VALUES(?,TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)),0)
        ON DUPLICATE KEY UPDATE rate_key=email_verification_send_limits.rate_key
        """, key, windowSeconds);
    int reserved = db.update("""
        UPDATE email_verification_send_limits SET
          send_count=IF(resets_at<=UTC_TIMESTAMP(6),1,send_count+1),
          resets_at=IF(resets_at<=UTC_TIMESTAMP(6),TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)),resets_at)
        WHERE rate_key=? AND (resets_at<=UTC_TIMESTAMP(6) OR send_count<?)
        """, windowSeconds, key, limit);
    require(reserved == 1, 429, "验证码发送次数过多，请稍后重试");
  }

  private void requireAvailableEmail(String email, String accountId) {
    var owners = db.queryForList("SELECT id FROM users WHERE bound_email=?", String.class, email);
    if (owners.isEmpty()) return;
    require(!owners.get(0).equals(accountId), 409, "该邮箱已绑定到当前账号");
    throw new ApiError(409, "该邮箱已被其他账号使用");
  }

  private static boolean belongsToResetAccount(String actualId, String requestedId) {
    return actualId != null && (requestedId == null || actualId.equals(requestedId));
  }

  private ResetAccount resetAccount(String email, String accountId) {
    var owners = db.query("SELECT id,password_hash FROM users WHERE bound_email=? AND enabled=TRUE",
        (row, index) -> new ResetAccount(row.getString("id"), row.getString("password_hash")), email);
    if (owners.isEmpty() || !belongsToResetAccount(owners.get(0).id(), accountId)) return null;
    return owners.get(0);
  }

  private Code lockCode(String email, Purpose purpose) {
    var codes = db.query("""
        SELECT issue_id,account_id,code_hash,reset_token_hash,failed_attempts,expires_at>UTC_TIMESTAMP(6) AS active
        FROM email_verification_codes WHERE email=? AND purpose=? FOR UPDATE
        """, (row, index) -> new Code(row.getString("issue_id"), row.getString("account_id"),
            row.getBytes("code_hash"), row.getBytes("reset_token_hash"), row.getInt("failed_attempts"),
            row.getBoolean("active")), email, purpose.name());
    return codes.isEmpty() ? null : codes.get(0);
  }

  private String lockResetCredential(String accountId, String email) {
    var credentials = db.queryForList("""
        SELECT password_hash FROM users WHERE id=? AND bound_email=? AND enabled=TRUE FOR UPDATE
        """, String.class, accountId, email);
    return credentials.isEmpty() ? null : credentials.get(0);
  }

  private byte[] codeHash(String email, String issueId, String code, String passwordHash) {
    String challenge = email + ":" + issueId + ":" + code;
    // A password change invalidates reset codes issued for the previous credential.
    if (passwordHash != null) challenge += ":" + passwordHash;
    return hmacSha256(codeKey, challenge);
  }

  private static ApiError inactiveCode() {
    return new ApiError(400, "验证码无效或已过期，请重新获取");
  }

  private static ApiError invalidResetToken() {
    return new ApiError(400, "邮箱验证已失效，请重新验证");
  }

  private enum Purpose { BINDING, PASSWORD_RESET }

  private record Issue(String email, Purpose purpose, String id, String passwordHash) {}

  private record ResetAccount(String id, String passwordHash) {}

  private record Code(
      String issueId, String accountId, byte[] hash, byte[] resetTokenHash, int attempts, boolean active) {}

  private record VerifiedCode(String issueId, String passwordHash) {}
}
