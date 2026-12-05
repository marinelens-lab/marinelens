package org.marinelens;

import static org.marinelens.Support.fieldText;
import static org.marinelens.Support.require;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;

@Service
class ChatService {
  private static final Pattern USER_ID =
      Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
  private static final String PROFILE_COLUMNS = """
      u.id AS user_id,u.username,COALESCE(NULLIF(p.display_name,''),u.username) AS display_name,
        p.avatar IS NOT NULL AS has_avatar
      """;
  private static final Comparator<Contact> CONTACT_ORDER =
      Comparator.comparing(Contact::lastMessageAt, Comparator.nullsLast(Comparator.reverseOrder()))
          .thenComparing(Contact::name)
          .thenComparing(Contact::id);

  private final Store store;
  private final ChatAi ai;
  private final NamedParameterJdbcTemplate named;
  private final Set<String> aiBusy = ConcurrentHashMap.newKeySet();

  ChatService(Store store, ChatAi ai) {
    this.store = store;
    this.ai = ai;
    this.named = new NamedParameterJdbcTemplate(store.db);
  }

  record Contact(String id, String kind, String name, String username, String userId,
                 boolean hasAvatar, boolean fixed, Long lastMessageId, String lastMessage,
                 Instant lastMessageAt, long unreadCount) {}

  record FriendRequest(long id, String userId, String name, String username,
                       boolean hasAvatar, Instant createdAt) {}

  record Overview(List<Contact> contacts, List<FriendRequest> incomingRequests,
                  List<FriendRequest> outgoingRequests, boolean aiConfigured) {}

  record SearchResult(String userId, String name, String username, boolean hasAvatar,
                      String relationship) {}

  record Message(long id, String text, boolean mine, Instant createdAt) {}

  record History(List<Message> messages, boolean hasMore) {}

  record SendResult(List<Message> messages, String replyError) {}

  Overview overview(String userId, boolean support) {
    var seeds = new ArrayList<ContactSeed>();
    var incoming = new ArrayList<FriendRequest>();
    var outgoing = new ArrayList<FriendRequest>();
    if (support) {
      var users = store.db.query("SELECT " + PROFILE_COLUMNS + """
          FROM chat_threads t JOIN users u ON u.id=t.owner_id
          LEFT JOIN user_profiles p ON p.user_id=u.id
          WHERE t.kind='SUPPORT' AND u.enabled=TRUE
          """, (row, index) -> profile(row));
      for (var user : users) {
        seeds.add(new ContactSeed("support-" + user.id(), "SUPPORT", user, false,
            ThreadRef.support(user.id(), true)));
      }
    } else {
      seeds.add(new ContactSeed("admin", "ADMIN", Profile.fixed("管理员"), true,
          ThreadRef.support(userId, false)));
      seeds.add(new ContactSeed("ai", "AI", Profile.fixed("AI 助手"), true, ThreadRef.ai(userId)));
      var relationships = store.db.query("SELECT " + PROFILE_COLUMNS + """
          ,f.id,f.status,f.requester_id,f.requested_at
          FROM users viewer
          JOIN chat_friendships f ON f.low_user_id=viewer.id OR f.high_user_id=viewer.id
          JOIN users u ON u.id=CASE WHEN f.low_user_id=viewer.id THEN f.high_user_id ELSE f.low_user_id END
          LEFT JOIN user_profiles p ON p.user_id=u.id
          WHERE viewer.id=? AND viewer.account_role='USER'
            AND f.status<>'REJECTED' AND u.enabled=TRUE AND u.account_role='USER'
          ORDER BY f.requested_at DESC,f.id DESC
          """, (row, index) -> {
        var peer = profile(row);
        return new Relationship(
            new FriendRequest(row.getLong("id"), peer.id(), peer.name(), peer.username(),
                peer.hasAvatar(), row.getTimestamp("requested_at").toInstant()),
            peer, row.getString("status"), row.getString("requester_id"));
      }, userId);
      for (var relation : relationships) {
        var peer = relation.peer();
        if ("ACCEPTED".equals(relation.status())) {
          seeds.add(new ContactSeed("user-" + peer.id(), "FRIEND", peer, false,
              ThreadRef.friend(Pair.of(userId, peer.id()))));
        } else if (userId.equals(relation.requesterId())) {
          outgoing.add(relation.request());
        } else {
          incoming.add(relation.request());
        }
      }
    }
    var summaries = summaries(userId, support, seeds);
    var contacts = new ArrayList<Contact>();
    for (var seed : seeds) contacts.add(seed.toContact(summaries.get(seed.thread().id())));
    contacts.subList(support ? 0 : 2, contacts.size()).sort(CONTACT_ORDER);
    return new Overview(contacts, incoming, outgoing, ai.configured());
  }

  List<SearchResult> search(String userId, String q) {
    String term = fieldText(q, 60, "搜索内容");
    if (term.isEmpty()) return List.of();
    String pattern = "%" + term.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    return store.db.query("SELECT " + PROFILE_COLUMNS + """
        ,CASE WHEN u.account_role='ADMIN' THEN 'FIXED'
          WHEN f.status='ACCEPTED' THEN 'FRIEND'
          WHEN f.status='PENDING' AND f.requester_id=viewer.id THEN 'OUTGOING'
          WHEN f.status='PENDING' THEN 'INCOMING'
          ELSE 'NONE' END AS relationship
        FROM users viewer
        JOIN users u ON u.id<>viewer.id AND u.enabled=TRUE
        LEFT JOIN user_profiles p ON p.user_id=u.id
        LEFT JOIN chat_friendships f ON viewer.account_role='USER' AND u.account_role='USER'
          AND f.low_user_id=LEAST(u.id,viewer.id) AND f.high_user_id=GREATEST(u.id,viewer.id)
        WHERE viewer.id=? AND (u.username LIKE ? ESCAPE '!' OR p.display_name LIKE ? ESCAPE '!')
        ORDER BY u.username<>?,u.username,u.id LIMIT 25
        """, (row, index) -> {
      var user = profile(row);
      return new SearchResult(user.id(), user.name(), user.username(), user.hasAvatar(),
          row.getString("relationship"));
    }, userId, pattern, pattern, term);
  }

  void requestFriend(String userId, String targetId) {
    Pair pair = checkedPair(userId, targetId);
    store.tx.executeWithoutResult(tx -> {
      var accounts = lockActivePair(pair);
      require(accounts.stream().noneMatch(account -> targetId.equals(account.get("id"))
              && "ADMIN".equals(account.get("account_role"))),
          409, "管理员是固定联系人，请直接发消息");
      require(accounts.stream().allMatch(account -> "USER".equals(account.get("account_role"))),
          403, "仅普通账号可以发送好友申请");
      // A fresh request gets a new ID, so a late response cannot act on a later request.
      store.db.update("""
          DELETE FROM chat_friendships WHERE low_user_id=? AND high_user_id=? AND status='REJECTED'
          """, pair.low(), pair.high());
      store.db.update("""
          INSERT INTO chat_friendships(low_user_id,high_user_id,requester_id,status)
          VALUES(?,?,?,'PENDING') ON DUPLICATE KEY UPDATE id=chat_friendships.id
          """, pair.low(), pair.high(), userId);
    });
  }

  void decideRequest(String userId, long requestId, boolean accept) {
    String decision = accept ? "ACCEPTED" : "REJECTED";
    store.tx.executeWithoutResult(tx -> {
      var states = store.db.queryForList("""
          SELECT f.status FROM chat_friendships f
          WHERE f.id=? AND (f.low_user_id=? OR f.high_user_id=?) AND f.requester_id<>?
            AND NOT EXISTS (
              SELECT 1 FROM users u WHERE u.id IN (f.low_user_id,f.high_user_id)
                AND u.account_role<>'USER'
            )
          FOR UPDATE
          """, String.class, requestId, userId, userId, userId);
      require(!states.isEmpty(), 404, "好友申请不存在");
      String state = states.get(0);
      require("PENDING".equals(state) || decision.equals(state), 409, "好友申请已处理");
      if ("PENDING".equals(state)) {
        store.db.update("UPDATE chat_friendships SET status=? WHERE id=?", decision, requestId);
      }
    });
  }

  void removeFriend(String userId, String targetId) {
    Pair pair = checkedPair(userId, targetId);
    store.db.update("""
        DELETE FROM chat_friendships WHERE low_user_id=? AND high_user_id=? AND status='ACCEPTED'
          AND NOT EXISTS (
            SELECT 1 FROM users u WHERE u.id IN (chat_friendships.low_user_id,chat_friendships.high_user_id)
              AND u.account_role<>'USER'
          )
        """, pair.low(), pair.high());
  }

  History history(String userId, boolean administrator, String contactId, Long before, int limit) {
    require(limit >= 1 && limit <= 100 && (before == null || before > 0), 400, "消息分页参数无效");
    var thread = conversation(userId, administrator, contactId, false);
    var rows = recentMessages(thread, before == null ? Long.MAX_VALUE : before, limit + 1);
    boolean more = rows.size() > limit;
    var messages = new ArrayList<Message>(Math.min(rows.size(), limit));
    for (int index = Math.min(rows.size(), limit) - 1; index >= 0; index--) {
      messages.add(rows.get(index).forReader(userId, thread));
    }
    return new History(messages, more);
  }

  void markRead(String userId, boolean administrator, String contactId, Long throughId) {
    require(throughId != null && throughId > 0, 400, "消息编号无效");
    var thread = conversation(userId, administrator, contactId, false);
    require(Boolean.TRUE.equals(store.db.queryForObject("""
        SELECT EXISTS(SELECT 1 FROM chat_messages WHERE thread_id=? AND id=?)
        """, Boolean.class, thread.id(), throughId)), 404, "消息不存在");
    store.db.update("""
        INSERT INTO chat_reads(thread_id,user_id,support_view,through_id)
        VALUES(?,?,?,?) AS incoming
        ON DUPLICATE KEY UPDATE through_id=GREATEST(chat_reads.through_id,incoming.through_id)
        """, thread.id(), userId, thread.supportView(), throughId);
  }

  SendResult send(String userId, boolean administrator, String contactId, String entered, String page) {
    String text = fieldText(entered, 2000, "消息");
    require(!text.isEmpty(), 400, "请输入消息");
    if ("ai".equals(contactId)) return sendToAi(userId, text, page, administrator);
    return store.tx.execute(tx -> {
      var thread = conversation(userId, administrator, contactId, true);
      var sent = append(thread, userId, thread.supportView() ? "SUPPORT" : "USER", text);
      return new SendResult(List.of(sent.forReader(userId, thread)), null);
    });
  }

  private SendResult sendToAi(String userId, String text, String page, boolean administrator) {
    require(ai.configured(), 503, "AI 助手尚未配置，请联系管理员");
    require(aiBusy.add(userId), 409, "AI 助手正在回复，请稍等");
    var thread = ThreadRef.ai(userId);
    try {
      var sent = store.tx.execute(tx -> append(thread, userId, "USER", text)).forReader(userId, thread);
      var recent = new ArrayList<>(recentMessages(thread, Long.MAX_VALUE, 16));
      Collections.reverse(recent);
      var turns = recent.stream()
          .map(message -> new ChatAi.Turn("AI".equals(message.authorKind()) ? "assistant" : "user", message.body()))
          .toList();
      String reply;
      try {
        reply = ai.reply(turns, page, administrator);
      } catch (ChatAi.ReplyError e) {
        return new SendResult(List.of(sent), e.getMessage());
      }
      var answer = store.tx.execute(tx -> append(thread, null, "AI", reply)).forReader(userId, thread);
      return new SendResult(List.of(sent, answer), null);
    } finally {
      aiBusy.remove(userId);
    }
  }

  private ThreadRef conversation(String userId, boolean administrator, String id, boolean writing) {
    if ("admin".equals(id)) return ThreadRef.support(userId, false);
    if ("ai".equals(id)) return ThreadRef.ai(userId);
    if (id.startsWith("support-")) {
      require(administrator, 403, "需要管理员权限");
      String owner = id.substring("support-".length());
      require(validUserId(owner), 404, "会话不存在");
      var thread = ThreadRef.support(owner, true);
      require(Boolean.TRUE.equals(store.db.queryForObject("""
          SELECT EXISTS(SELECT 1 FROM chat_threads t JOIN users u ON u.id=t.owner_id
                        WHERE t.id=? AND u.enabled=TRUE)
          """, Boolean.class, thread.id())), 404, "会话不存在");
      return thread;
    }
    require(!administrator && id.startsWith("user-"), 404, "会话不存在");
    String peerId = id.substring("user-".length());
    Pair pair = checkedPair(userId, peerId);
    if (writing) lockActivePair(pair);
    String query = """
        SELECT f.id FROM chat_friendships f JOIN users u ON u.id=?
        WHERE f.low_user_id=? AND f.high_user_id=? AND f.status='ACCEPTED'
          AND u.enabled=TRUE AND u.account_role='USER'
        """;
    var accepted = store.db.queryForList(writing ? query + " FOR UPDATE" : query,
        Long.class, peerId, pair.low(), pair.high());
    require(!accepted.isEmpty(), 404, "好友会话不存在");
    return ThreadRef.friend(pair);
  }

  private List<Map<String, Object>> lockActivePair(Pair pair) {
    var accounts = store.db.queryForList("""
        SELECT id,account_role FROM users WHERE id IN (?,?) AND enabled=TRUE ORDER BY id FOR UPDATE
        """, pair.low(), pair.high());
    require(accounts.size() == 2, 404, "账号不存在或已停用");
    return accounts;
  }

  private Map<String, Summary> summaries(String userId, boolean support, List<ContactSeed> seeds) {
    if (seeds.isEmpty()) return Map.of();
    var result = new HashMap<String, Summary>();
    named.query("""
        SELECT m.thread_id,m.id,m.body,m.created_at,
          (SELECT COUNT(*) FROM chat_messages unread
           WHERE unread.thread_id=t.id AND unread.id>COALESCE(r.through_id,0)
             AND ((t.kind='SUPPORT' AND unread.author_kind=:supportInbound)
               OR (t.kind<>'SUPPORT' AND (unread.author_id IS NULL OR unread.author_id<>:userId))))
          AS unread_count
        FROM chat_threads t JOIN chat_messages m ON m.id=(
          SELECT MAX(latest.id) FROM chat_messages latest WHERE latest.thread_id=t.id
        )
        LEFT JOIN chat_reads r ON r.thread_id=t.id AND r.user_id=:userId AND r.support_view=:support
        WHERE t.id IN (:threads)
        """, Map.of("userId", userId, "support", support, "supportInbound", support ? "USER" : "SUPPORT",
        "threads", seeds.stream().map(seed -> seed.thread().id()).toList()), row -> {
      result.put(row.getString("thread_id"), new Summary(row.getLong("id"), row.getString("body"),
          row.getTimestamp("created_at").toInstant(), row.getLong("unread_count")));
    });
    return result;
  }

  private List<StoredMessage> recentMessages(ThreadRef thread, long before, int limit) {
    return store.db.query("""
        SELECT id,author_id,author_kind,body,created_at FROM chat_messages
        WHERE thread_id=? AND id<? ORDER BY id DESC LIMIT ?
        """, (row, index) -> storedMessage(row), thread.id(), before, limit);
  }

  private StoredMessage append(ThreadRef thread, String author, String kind, String body) {
    // Lock the conversation until insertion commits so a read watermark cannot skip a pending message.
    store.db.update("""
        INSERT INTO chat_threads(id,kind,owner_id,peer_id) VALUES(?,?,?,?)
        ON DUPLICATE KEY UPDATE id=chat_threads.id
        """, thread.id(), thread.kind(), thread.ownerId(), thread.peerId());
    var keys = new GeneratedKeyHolder();
    store.db.update(connection -> {
      PreparedStatement statement = connection.prepareStatement("""
          INSERT INTO chat_messages(thread_id,author_id,author_kind,body) VALUES(?,?,?,?)
          """, Statement.RETURN_GENERATED_KEYS);
      statement.setString(1, thread.id());
      statement.setString(2, author);
      statement.setString(3, kind);
      statement.setString(4, body);
      return statement;
    }, keys);
    var key = keys.getKey();
    if (key == null) throw new IllegalStateException("Missing generated message ID");
    return store.db.queryForObject("""
        SELECT id,author_id,author_kind,body,created_at FROM chat_messages WHERE id=?
        """, (row, index) -> storedMessage(row), key.longValue());
  }

  private static Profile profile(ResultSet row) throws SQLException {
    return new Profile(row.getString("user_id"), row.getString("display_name"), row.getString("username"),
        row.getBoolean("has_avatar"));
  }

  private static StoredMessage storedMessage(ResultSet row) throws SQLException {
    return new StoredMessage(row.getLong("id"), row.getString("author_id"), row.getString("author_kind"),
        row.getString("body"), row.getTimestamp("created_at").toInstant());
  }

  private static boolean validUserId(String id) {
    return id != null && USER_ID.matcher(id).matches();
  }

  private static Pair checkedPair(String userId, String peerId) {
    require(validUserId(peerId) && !userId.equals(peerId), 400, "请选择其他普通联系人");
    return Pair.of(userId, peerId);
  }

  private record Profile(String id, String name, String username, boolean hasAvatar) {
    static Profile fixed(String name) {
      return new Profile(null, name, null, false);
    }
  }

  private record Pair(String low, String high) {
    static Pair of(String first, String second) {
      return first.compareTo(second) < 0 ? new Pair(first, second) : new Pair(second, first);
    }
  }

  private record Relationship(FriendRequest request, Profile peer, String status, String requesterId) {}

  private record ContactSeed(String id, String kind, Profile user, boolean fixed, ThreadRef thread) {
    Contact toContact(Summary summary) {
      return new Contact(id, kind, user.name(), user.username(), user.id(), user.hasAvatar(), fixed,
          summary == null ? null : summary.id(), summary == null ? null : summary.text(),
          summary == null ? null : summary.time(), summary == null ? 0 : summary.unreadCount());
    }
  }

  private record Summary(long id, String text, Instant time, long unreadCount) {}

  private record ThreadRef(String id, String kind, String ownerId, String peerId, boolean supportView) {
    static ThreadRef support(String owner, boolean supportView) {
      return new ThreadRef("support:" + owner, "SUPPORT", owner, null, supportView);
    }

    static ThreadRef ai(String owner) {
      return new ThreadRef("ai:" + owner, "AI", owner, null, false);
    }

    static ThreadRef friend(Pair pair) {
      return new ThreadRef("friend:" + pair.low() + ":" + pair.high(), "FRIEND", pair.low(), pair.high(), false);
    }
  }

  private record StoredMessage(long id, String authorId, String authorKind, String body, Instant createdAt) {
    Message forReader(String userId, ThreadRef thread) {
      boolean mine = "SUPPORT".equals(thread.kind())
          ? thread.supportView() == "SUPPORT".equals(authorKind) : userId.equals(authorId);
      return new Message(id, body, mine, createdAt);
    }
  }
}
