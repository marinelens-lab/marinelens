package org.marinelens;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class ChatServiceTest {
  private static final String ADMIN_ID = "10000000-0000-0000-0000-000000000001";
  private static final String USER_ID = "20000000-0000-0000-0000-000000000002";

  @TempDir Path storage;
  private ChatService chat;

  @BeforeEach
  void setUp() throws IOException {
    var db = new JdbcTemplate() {
      @Override
      public List<Map<String, Object>> queryForList(String sql, Object... args) {
        assertArrayEquals(new Object[] {ADMIN_ID, USER_ID}, args);
        return List.of(Map.of("id", ADMIN_ID, "account_role", "ADMIN"),
            Map.of("id", USER_ID, "account_role", "USER"));
      }

      @Override
      public int update(String sql, Object... args) {
        return fail("A friendship containing an administrator must never be written");
      }
    };
    var tx = new TransactionTemplate() {
      @Override
      public <T> T execute(TransactionCallback<T> action) {
        return action.doInTransaction(new SimpleTransactionStatus());
      }
    };
    chat = new ChatService(new Store(db, tx, storage.toString()), null);
  }

  @Test
  void directsUsersToTheExistingAdministratorContact() {
    var error = assertThrows(ApiError.class, () -> chat.requestFriend(USER_ID, ADMIN_ID));

    assertEquals(409, error.status);
    assertEquals("管理员是固定联系人，请直接发消息", error.getMessage());
  }

  @Test
  void preventsAnAdministratorFromCreatingAnOrdinaryFriendship() {
    var error = assertThrows(ApiError.class, () -> chat.requestFriend(ADMIN_ID, USER_ID));

    assertEquals(403, error.status);
  }
}
