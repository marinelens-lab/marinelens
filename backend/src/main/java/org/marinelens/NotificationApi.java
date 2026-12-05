package org.marinelens;

import static org.marinelens.Support.*;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.web.bind.annotation.*;

/** 任务包二：互动通知的列表、未读数与已读标记。 */
@RestController
@RequestMapping("/api/notifications")
class NotificationApi {
  private static final int LIMIT = 50;
  private static final Map<String, List<String>> TABS =
      Map.of(
          "all", List.of(Notifications.LIKE, Notifications.COMMENT_LIKE, Notifications.REPLY,
              Notifications.MENTION),
          "like", List.of(Notifications.LIKE, Notifications.COMMENT_LIKE),
          "reply", List.of(Notifications.REPLY),
          "mention", List.of(Notifications.MENTION));

  private final Store s;

  NotificationApi(Store s) {
    this.s = s;
  }

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record Batch(List<String> ids) {}

  @GetMapping
  Map<String, Object> list(
      HttpServletRequest request,
      @RequestParam(defaultValue = "all") String type,
      @RequestParam(defaultValue = "1") int page) {
    List<String> types = TABS.get(type);
    require(types != null && page >= 1, 400, "无效的通知筛选条件");
    String placeholders = String.join(",", Collections.nCopies(types.size(), "?"));
    var args = new ArrayList<Object>();
    args.add(uid(request));
    args.addAll(types);
    args.add(LIMIT + 1);
    args.add((long) (page - 1) * LIMIT);
    var rows =
        s.db.queryForList(
            """
            WITH ranked AS (
              SELECT n.*,
                ROW_NUMBER() OVER (
                  PARTITION BY n.type,n.target ORDER BY n.created_at DESC,n.id DESC
                ) AS position_in_group
              FROM community_notifications n
              WHERE n.recipient_id=? AND n.type IN (%s)
            ),
            page_groups AS (
              SELECT type,target,created_at,id FROM ranked WHERE position_in_group=1
              ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?
            )
            SELECT n.id,n.type,n.target,n.post_id,n.comment_id,n.read_at,n.created_at,
              n.actor_id,
              COALESCE(NULLIF(ap.display_name,''),au.username) AS actor_name,
              ap.avatar IS NOT NULL AS actor_has_avatar,
              p.kind AS post_kind,
              COALESCE(NULLIF(p.title,''), LEFT(p.body,40)) AS post_title,
              c.body AS comment_body
            FROM page_groups g JOIN ranked n ON n.type=g.type AND n.target=g.target
            JOIN users au ON au.id=n.actor_id
            LEFT JOIN user_profiles ap ON ap.user_id=au.id
            LEFT JOIN community_posts p ON p.id=n.post_id
            LEFT JOIN community_comments c ON c.id=n.comment_id AND c.deleted=FALSE
            ORDER BY g.created_at DESC,g.id DESC,n.created_at DESC,n.id DESC
            """.formatted(placeholders),
            args.toArray());
    var groups = group(rows);
    return Map.of("items", groups.subList(0, Math.min(LIMIT, groups.size())),
        "has_more", groups.size() > LIMIT);
  }

  @GetMapping("/unread-count")
  Map<String, Object> unread(HttpServletRequest request) {
    long count =
        s.db.queryForObject(
            "SELECT COUNT(*) FROM community_notifications WHERE recipient_id=? AND read_at IS NULL",
            Long.class,
            uid(request));
    return Map.of("unread", count);
  }

  @PutMapping("/read")
  Map<String, Object> read(HttpServletRequest request, @RequestBody Batch batch) {
    var ids = batch == null || batch.ids() == null ? List.<String>of() : batch.ids();
    require(!ids.isEmpty() && ids.size() <= 200, 400, "请选择要标记的通知");
    String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
    var args = new ArrayList<Object>();
    args.add(uid(request));
    args.addAll(ids);
    int changed =
        s.db.update(
            "UPDATE community_notifications SET read_at=CURRENT_TIMESTAMP(6)"
                + " WHERE recipient_id=? AND read_at IS NULL AND id IN ("
                + placeholders
                + ")",
            args.toArray());
    return Map.of("updated", changed, "unread", unread(request).get("unread"));
  }

  @PutMapping("/read-all")
  Map<String, Object> readAll(HttpServletRequest request) {
    int changed =
        s.db.update(
            "UPDATE community_notifications SET read_at=CURRENT_TIMESTAMP(6)"
                + " WHERE recipient_id=? AND read_at IS NULL",
            uid(request));
    return Map.of("updated", changed, "unread", unread(request).get("unread"));
  }

  /** 同一类通知（同一条发布会话/同一条评论）合并成一条，前端显示「A 等 3 人」。 */
  private static List<Map<String, Object>> group(List<Map<String, Object>> rows) {
    var buckets = new LinkedHashMap<String, List<Map<String, Object>>>();
    for (var row : rows) {
      String key = row.get("type") + ":" + row.get("target");
      buckets.computeIfAbsent(key, unused -> new ArrayList<>()).add(row);
    }
    var items = new ArrayList<Map<String, Object>>(buckets.size());
    for (var bucket : buckets.values()) {
      var item = new LinkedHashMap<>(bucket.get(0));
      item.remove("read_at");
      item.put("read", bucket.stream().allMatch(row -> row.get("read_at") != null));
      Object avatar = item.get("actor_has_avatar");
      item.put("actor_has_avatar", Boolean.TRUE.equals(avatar) || (avatar instanceof Number n && n.intValue() != 0));
      item.put("group_size", bucket.size());
      item.put("group_ids", bucket.stream().map(row -> row.get("id")).toList());
      item.put("group_actors",
          bucket.stream()
              .map(row -> row.get("actor_name"))
              .distinct()
              .limit(3)
              .toList());
      items.add(item);
    }
    return items;
  }
}
