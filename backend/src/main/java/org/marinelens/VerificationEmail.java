package org.marinelens;

import static org.marinelens.Support.require;

import jakarta.annotation.PostConstruct;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

@Component
class VerificationEmail {
  private static final Logger LOG = LoggerFactory.getLogger(VerificationEmail.class);
  private final JdbcTemplate db;
  private final JavaMailSender sender;
  private final boolean testMode, configured;
  private final String bindAddress, from;

  VerificationEmail(
      JdbcTemplate db,
      JavaMailSender sender,
      @Value("${app.verification-email.test-mode}") boolean testMode,
      @Value("${server.address}") String bindAddress,
      @Value("${spring.mail.host}") String host,
      @Value("${spring.mail.username}") String from,
      @Value("${spring.mail.password}") String password) {
    this.db = db;
    this.sender = sender;
    this.testMode = testMode;
    this.bindAddress = bindAddress;
    this.from = from;
    configured = !host.isBlank() && !from.isBlank() && !password.isBlank();
  }

  @PostConstruct
  void validateTestMode() {
    if (!testMode) return;
    require(List.of("127.0.0.1", "::1", "[::1]").contains(bindAddress), 500,
        "邮件测试模式仅支持本机回环地址");
    String database = db.queryForObject("SELECT DATABASE()", String.class);
    require(database != null && (database.endsWith("_test")
        || database.matches("marinelens_task1(?:_[a-z0-9]+)*_demo")), 500,
        "邮件测试模式须使用独立测试或任务一演示数据库");
  }

  boolean testMode() {
    return testMode;
  }

  void requireReady(boolean testOnly) {
    require(!testOnly || testMode, 400, "当前环境未启用邮件测试模式");
    require(testMode || configured, 503, "邮件服务暂不可用，请联系管理员");
  }

  void send(String email, String code, boolean passwordReset) {
    if (testMode) return;
    String purpose = passwordReset ? "密码重置" : "邮箱";
    var message = new SimpleMailMessage();
    message.setFrom(from);
    message.setTo(email);
    message.setSubject("MarineLens " + purpose + "验证码");
    message.setText("您的 MarineLens " + purpose + "验证码为 " + code + "，5 分钟内有效。请妥善保管验证码。");
    try {
      sender.send(message);
    } catch (MailException e) {
      LOG.warn("验证码邮件发送失败 ({})", e.getClass().getSimpleName());
      throw new ApiError(502, "邮件发送失败，请稍后重试");
    }
  }
}
