package org.marinelens;

import static org.marinelens.Support.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class EmailVerification {
  private static final Pattern EMAIL = Pattern.compile(
      "[a-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[a-z0-9!#$%&'*+/=?^_`{|}~-]+)*"
          + "@[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+",
      Pattern.CASE_INSENSITIVE);
  private static final int CODE_SECONDS = 300, RESEND_SECONDS = 60, MAX_ATTEMPTS = 5;
  private static final SecureRandom RANDOM = new SecureRandom();

  private final JdbcTemplate db;
  private final TransactionTemplate tx;
  private final VerificationEmail mail;
  private final byte[] codeKey;

  EmailVerification(
      JdbcTemplate db,
      TransactionTemplate tx,
      VerificationEmail mail,
      @Value("${spring.mail.password}") String smtpPassword) {
    this.db = db;
    this.tx = tx;
    this.mail = mail;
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
    String email = normalizeEmail(rawEmail);
    String issueId = id();
    tx.executeWithoutResult(status -> {
      // The upsert locks this address even when a verification request creates its first row.
      db.update("""
          INSERT INTO email_verification_codes(email,issue_id,issued_at,expires_at)
          VALUES(?,?,UTC_TIMESTAMP(6),TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)))
          ON DUPLICATE KEY UPDATE email=email_verification_codes.email
          """, email, issueId, CODE_SECONDS);
      requireAvailableEmail(email, accountId);
      mail.requireReady(testOnly);
      int reserved = db.update("""
          UPDATE email_verification_codes SET issue_id=?,account_id=?,code_hash=NULL,failed_attempts=0,
            issued_at=UTC_TIMESTAMP(6),expires_at=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6))
          WHERE email=? AND (issue_id=? OR issued_at<=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)))
          """, issueId, accountId, CODE_SECONDS, email, issueId, -RESEND_SECONDS);
      require(reserved == 1, 429, "验证码发送过于频繁，请稍后重试");
      reserveSend(hash("email:" + email), 5, 24 * 60 * 60);
      reserveSend(hash("ip:" + clientAddress), 20, 60 * 60);
    });

    String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
    mail.send(email, code);
    int activated = db.update("""
        UPDATE email_verification_codes SET code_hash=?,expires_at=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6))
        WHERE email=? AND issue_id=? AND expires_at>UTC_TIMESTAMP(6)
        """, codeHash(email, issueId, code), CODE_SECONDS, email, issueId);
    require(activated == 1, 503, "本次验证码请求已失效，请重新获取");
    return testOnly ? Map.of("retry_after_seconds", RESEND_SECONDS, "test_code", code)
        : Map.of("retry_after_seconds", RESEND_SECONDS);
  }

  void withVerifiedEmail(
      String rawEmail, String rawCode, String accountId, Consumer<String> saveBinding) {
    String email = normalizeEmail(rawEmail);
    String code = fieldText(rawCode, 6, "验证码");
    require(code.matches("[0-9]{6}"), 400, "请输入 6 位邮箱验证码");
    try {
      ApiError invalidCode = tx.execute(status -> {
        var codes = db.query("""
            SELECT issue_id,account_id,code_hash,failed_attempts,expires_at>UTC_TIMESTAMP(6) AS active
            FROM email_verification_codes WHERE email=? FOR UPDATE
            """, (row, index) -> new Code(row.getString("issue_id"), row.getString("account_id"),
                row.getBytes("code_hash"), row.getInt("failed_attempts"), row.getBoolean("active")), email);
        requireAvailableEmail(email, accountId);
        if (codes.isEmpty()) return inactiveCode();
        var saved = codes.get(0);
        if (!saved.active() || saved.hash() == null || !Objects.equals(saved.accountId(), accountId)) {
          return inactiveCode();
        }
        if (saved.attempts() >= MAX_ATTEMPTS) {
          return new ApiError(429, "验证码错误次数过多，请重新获取");
        }
        if (!MessageDigest.isEqual(saved.hash(), codeHash(email, saved.issueId(), code))) {
          db.update("UPDATE email_verification_codes SET failed_attempts=failed_attempts+1 WHERE email=?",
              email);
          // Return the validation error so the transaction commits the failed attempt.
          return new ApiError(400, "验证码错误");
        }
        saveBinding.accept(email);
        db.update("UPDATE email_verification_codes SET code_hash=NULL WHERE email=?", email);
        return null;
      });
      if (invalidCode != null) throw invalidCode;
    } catch (DuplicateKeyException e) {
      requireAvailableEmail(email, accountId);
      throw e;
    }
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

  private byte[] codeHash(String email, String issueId, String code) {
    return hmacSha256(codeKey, email + ":" + issueId + ":" + code);
  }

  private static ApiError inactiveCode() {
    return new ApiError(400, "验证码无效或已过期，请重新获取");
  }

  private record Code(String issueId, String accountId, byte[] hash, int attempts, boolean active) {}
}
