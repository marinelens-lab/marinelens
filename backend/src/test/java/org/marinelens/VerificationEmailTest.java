package org.marinelens;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

class VerificationEmailTest {
  @Test
  void normalizesOneMailboxAndRejectsInjectedRecipients() {
    assertEquals("diver+check@example.test", EmailVerification.normalizeEmail(" Diver+CHECK@Example.Test "));
    assertThrows(ApiError.class, () -> EmailVerification.normalizeEmail("diver..team@example.test"));
    assertThrows(ApiError.class, () -> EmailVerification.normalizeEmail("diver@example.test,else@example.test"));
    assertThrows(ApiError.class, () -> EmailVerification.normalizeEmail("diver@example.test\r\nBcc:else@example.test"));
  }

  @Test
  void addressesTheCodeOnlyToTheRequestedMailbox() {
    var sender = mock(JavaMailSender.class);
    var mail = new VerificationEmail(new JdbcTemplate(), sender, false, "127.0.0.1",
        "smtp.example.test", "sender@example.test", "local-fixture-key");
    mail.send("diver@example.test", "012345", true);

    var message = ArgumentCaptor.forClass(SimpleMailMessage.class);
    verify(sender).send(message.capture());
    assertEquals("sender@example.test", message.getValue().getFrom());
    assertArrayEquals(new String[] {"diver@example.test"}, message.getValue().getTo());
    assertEquals("MarineLens 密码重置验证码", message.getValue().getSubject());
    assertTrue(message.getValue().getText().contains("012345"));
  }
}
