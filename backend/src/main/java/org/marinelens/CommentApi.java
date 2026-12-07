package org.marinelens;

import static org.marinelens.CommunityApi.visiblePostAuthor;
import static org.marinelens.Support.*;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * 任务包二：评论、回复、评论点赞、收藏、阅读量与个人主页统计。
 *
 * <p>和 {@link CommunityApi} 共用 /api/community 前缀，但方法路径不重叠。
 */
@RestController
@RequestMapping("/api/community")
class CommentApi {
  private static final int MAX_BODY = 1000;
  private static final int LIST_PAGE_SIZE = 30;
  private static final Pattern MENTION = Pattern.compile("@([\\p{L}\\p{N}_-]{3,40})");
  private static final String PROFILE_POSTS = """
      SELECT p.id,p.author_id,p.kind,p.title,p.body,p.created_at,
        COALESCE(NULLIF(up.display_name,''),u.username) AS author_name,
        (SELECT COUNT(*) FROM community_likes WHERE post_id=p.id) AS like_count,
        (SELECT COUNT(*) FROM community_comments c JOIN users cu ON cu.id=c.author_id
          WHERE c.post_id=p.id AND c.deleted=FALSE AND cu.enabled=TRUE) AS comment_count,
        (SELECT COUNT(*) FROM community_favorites WHERE post_id=p.id) AS favorite_count,
        (SELECT COUNT(*) FROM community_views WHERE post_id=p.id) AS view_count
      FROM community_posts p JOIN users u ON u.id=p.author_id
      LEFT JOIN user_profiles up ON up.user_id=u.id
      """;

  private final Store s;

  CommentApi(Store s) {
    this.s = s;
  }

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record Draft(String body, String parentId) {}

  // ---------------------------------------------------------------- 评论

  @GetMapping("/posts/{id}/comments")
  Map<String, Object> comments(HttpServletRequest request, @PathVariable String id) {
    String viewer = uid(request);
    visiblePostAuthor(s, id, false);
    var rows =
        s.db.queryForList(
            """
            SELECT c.id,c.parent_id,c.created_at,
              CASE WHEN u.enabled=TRUE THEN c.author_id END AS author_id,
              CASE WHEN c.deleted=FALSE AND u.enabled=TRUE THEN c.body ELSE '' END AS body,
              (c.deleted=TRUE OR u.enabled=FALSE) AS deleted,
              CASE WHEN u.enabled=TRUE THEN COALESCE(NULLIF(up.display_name,''),u.username)
                ELSE '已停用用户' END AS author_name,
              (u.enabled=TRUE AND up.avatar IS NOT NULL) AS has_avatar,
              c.author_id=? AS mine,
              l.user_id IS NOT NULL AS liked,
              (SELECT COUNT(*) FROM community_comment_likes WHERE comment_id=c.id) AS like_count
            FROM community_comments c
            JOIN users u ON u.id=c.author_id
            LEFT JOIN user_profiles up ON up.user_id=u.id
            LEFT JOIN community_comment_likes l ON l.user_id=? AND l.comment_id=c.id
            WHERE c.post_id=? AND (u.enabled=TRUE OR c.parent_id IS NULL)
            ORDER BY c.created_at,c.id
            """,
            viewer,
            viewer,
            id);

    var byParent = new HashMap<String, List<Map<String, Object>>>();
    var roots = new ArrayList<Map<String, Object>>();
    for (var row : rows) {
      normalize(row, "mine", "liked", "has_avatar", "deleted");
      Object parent = row.get("parent_id");
      if (parent == null) roots.add(row);
      else byParent.computeIfAbsent(parent.toString(), unused -> new ArrayList<>()).add(row);
    }
    long total = rows.stream().filter(row -> !Boolean.TRUE.equals(row.get("deleted"))).count();
    for (var root : roots) {
      root.put("replies", byParent.getOrDefault(root.get("id").toString(), List.of()));
    }
    return Map.of("items", roots, "total", total);
  }

  @PostMapping("/posts/{id}/comments")
  Map<String, String> comment(
      HttpServletRequest request, @PathVariable String id, @RequestBody Draft draft) {
    String body = fieldText(draft.body(), MAX_BODY, "评论内容");
    require(!body.isEmpty(), 400, "评论内容不能为空");
    String author = uid(request);
    String parentId = blankToNull(draft.parentId());
    String commentId = id();
    s.tx.executeWithoutResult(
        tx -> {
          String recipient = visiblePostAuthor(s, id, true);
          String rootId = null;
          if (parentId != null) {
            var parent = visibleComment(parentId);
            require(id.equals(parent.get("post_id")), 400, "评论不属于这条发布");
            // 展示层保留两级，通知发给实际被回复的评论作者。
            rootId = Objects.toString(parent.get("parent_id"), parentId);
            recipient = parent.get("author_id").toString();
          }
          s.db.update(
              "INSERT INTO community_comments(id,post_id,author_id,parent_id,body) VALUES(?,?,?,?,?)",
              commentId, id, author, rootId, body);
          Notifications.push(s.db, recipient, author, Notifications.REPLY, commentId, id, commentId);
          notifyMentions(body, author, id, commentId);
        });
    return Map.of("id", commentId);
  }

  @DeleteMapping("/comments/{id}")
  Map<String, Boolean> deleteComment(HttpServletRequest request, @PathVariable String id) {
    return s.tx.execute(tx -> {
      var authors = s.db.queryForList(
          "SELECT author_id FROM community_comments WHERE id=? FOR UPDATE", String.class, id);
      require(!authors.isEmpty(), 404, "评论不存在");
      require(uid(request).equals(authors.get(0)), 403, "只能删除自己的评论");
      s.db.update("UPDATE community_comments SET deleted=TRUE,body='' WHERE id=?", id);
      return Map.of("ok", true);
    });
  }

  @PutMapping("/comments/{id}/like")
  Map<String, Object> likeComment(HttpServletRequest request, @PathVariable String id) {
    return s.tx.execute(tx -> {
      var comment = visibleComment(id);
      int changed = s.db.update(
          "INSERT IGNORE INTO community_comment_likes(comment_id,user_id) VALUES(?,?)",
          id, uid(request));
      if (changed == 1) {
        Notifications.push(s.db, comment.get("author_id").toString(), uid(request),
            Notifications.COMMENT_LIKE, id, comment.get("post_id").toString(), id);
      }
      return commentLikeStatus(id, true);
    });
  }

  @DeleteMapping("/comments/{id}/like")
  Map<String, Object> unlikeComment(HttpServletRequest request, @PathVariable String id) {
    return s.tx.execute(tx -> {
      visibleComment(id);
      s.db.update(
          "DELETE FROM community_comment_likes WHERE comment_id=? AND user_id=?", id, uid(request));
      return commentLikeStatus(id, false);
    });
  }

  // ---------------------------------------------------------------- 收藏

  @PutMapping("/posts/{id}/favorite")
  Map<String, Object> favorite(HttpServletRequest request, @PathVariable String id) {
    return s.tx.execute(tx -> {
      visiblePostAuthor(s, id, true);
      s.db.update(
          "INSERT IGNORE INTO community_favorites(post_id,user_id) VALUES(?,?)", id, uid(request));
      return favoriteStatus(id, true);
    });
  }

  @DeleteMapping("/posts/{id}/favorite")
  Map<String, Object> unfavorite(HttpServletRequest request, @PathVariable String id) {
    return s.tx.execute(tx -> {
      visiblePostAuthor(s, id, true);
      s.db.update(
          "DELETE FROM community_favorites WHERE post_id=? AND user_id=?", id, uid(request));
      return favoriteStatus(id, false);
    });
  }

  // ---------------------------------------------------------------- 阅读量

  /**
   * 记录一次阅读。主键 (post_id,user_id) 保证同一账号只计一次，作者本人不计入。
   */
  @PostMapping("/posts/{id}/view")
  Map<String, Object> view(HttpServletRequest request, @PathVariable String id) {
    return s.tx.execute(tx -> {
      String author = visiblePostAuthor(s, id, true);
      String viewer = uid(request);
      if (!viewer.equals(author)) {
        s.db.update("INSERT IGNORE INTO community_views(post_id,user_id) VALUES(?,?)", id, viewer);
      }
      return Map.of("views", viewCount(id));
    });
  }

  // ---------------------------------------------------------------- 我的列表

  @GetMapping("/me/favorites")
  Map<String, Object> myFavorites(
      HttpServletRequest request, @RequestParam(defaultValue = "1") int page) {
    return listed(PROFILE_POSTS + """
        JOIN community_favorites fv ON p.id=fv.post_id
        WHERE fv.user_id=? AND u.enabled=TRUE
        ORDER BY fv.created_at DESC,p.id DESC
        """, uid(request), page);
  }

  @GetMapping("/me/liked")
  Map<String, Object> myLiked(
      HttpServletRequest request, @RequestParam(defaultValue = "1") int page) {
    return listed(PROFILE_POSTS + """
        JOIN community_likes lk ON p.id=lk.post_id
        WHERE lk.user_id=? AND u.enabled=TRUE
        ORDER BY p.created_at DESC,p.id DESC
        """, uid(request), page);
  }

  // ---------------------------------------------------------------- 个人主页统计

  @GetMapping("/users/{id}/stats")
  ResponseEntity<Map<String, Object>> stats(HttpServletRequest request, @PathVariable String id) {
    var rows = s.db.query("""
        SELECT
          EXISTS(SELECT 1 FROM community_follows f WHERE f.follower_id=? AND f.followed_id=u.id) AS viewer_follows,
          (SELECT COUNT(*) FROM community_follows f JOIN users followed ON followed.id=f.followed_id
            WHERE f.follower_id=u.id AND followed.enabled=TRUE) AS following,
          (SELECT COUNT(*) FROM community_follows f JOIN users follower ON follower.id=f.follower_id
            WHERE f.followed_id=u.id AND follower.enabled=TRUE) AS followers,
          (SELECT COUNT(*) FROM community_posts p WHERE p.author_id=u.id) AS posts,
          (SELECT COUNT(*) FROM community_views v
            JOIN community_posts p ON p.id=v.post_id WHERE p.author_id=u.id) AS views,
          (SELECT COUNT(*) FROM community_likes l JOIN community_posts p ON p.id=l.post_id
            WHERE p.author_id=u.id AND l.user_id<>u.id)
          + (SELECT COUNT(*) FROM community_comment_likes l
            JOIN community_comments c ON c.id=l.comment_id
            JOIN community_posts p ON p.id=c.post_id
            JOIN users post_author ON post_author.id=p.author_id AND post_author.enabled=TRUE
            WHERE c.author_id=u.id AND c.deleted=FALSE AND l.user_id<>u.id) AS likes_received
        FROM users u WHERE u.id=? AND u.enabled=TRUE
        """, (row, index) -> Map.<String, Object>of(
            "following", row.getLong("following"), "followers", row.getLong("followers"),
            "viewer_follows", row.getBoolean("viewer_follows"), "posts", row.getLong("posts"),
            "views", row.getLong("views"), "likes_received", row.getLong("likes_received")), uid(request), id);
    require(!rows.isEmpty(), 404, "用户不存在或不可用");
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rows.get(0));
  }

  // ---------------------------------------------------------------- 关注 / 粉丝列表

  @GetMapping("/users/{id}/followers")
  ResponseEntity<List<Map<String, Object>>> followers(
      HttpServletRequest request, @PathVariable String id) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(people(request, id, true));
  }

  @GetMapping("/users/{id}/following")
  ResponseEntity<List<Map<String, Object>>> following(
      HttpServletRequest request, @PathVariable String id) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(people(request, id, false));
  }

  /**
   * followers=true 取「关注该用户的人」，false 取「该用户关注的人」。
   *
   * <p>{@code viewer_follows} 表示当前登录者是否已关注列表中的这个人，前端据此直接显示关注/已关注。
   */
  private List<Map<String, Object>> people(
      HttpServletRequest request, String id, boolean followers) {
    require(
        !s.db.queryForList("SELECT id FROM users WHERE id=? AND enabled=TRUE", id).isEmpty(),
        404,
        "用户不存在或不可用");
    String viewer = uid(request);
    String sql =
        followers
            ? """
            SELECT u.id,u.username,
              COALESCE(NULLIF(up.display_name,''),u.username) AS name,
              up.avatar IS NOT NULL AS has_avatar,
              u.id=? AS mine,
              EXISTS(SELECT 1 FROM community_follows x
                WHERE x.follower_id=? AND x.followed_id=u.id) AS viewer_follows
            FROM community_follows f
            JOIN users u ON u.id=f.follower_id AND u.enabled=TRUE
            LEFT JOIN user_profiles up ON up.user_id=u.id
            WHERE f.followed_id=?
            ORDER BY name,u.id
            """
            : """
            SELECT u.id,u.username,
              COALESCE(NULLIF(up.display_name,''),u.username) AS name,
              up.avatar IS NOT NULL AS has_avatar,
              u.id=? AS mine,
              EXISTS(SELECT 1 FROM community_follows x
                WHERE x.follower_id=? AND x.followed_id=u.id) AS viewer_follows
            FROM community_follows f
            JOIN users u ON u.id=f.followed_id AND u.enabled=TRUE
            LEFT JOIN user_profiles up ON up.user_id=u.id
            WHERE f.follower_id=?
            ORDER BY name,u.id
            """;
    var rows = s.db.queryForList(sql, viewer, viewer, id);
    for (var row : rows) {
      for (String flag : List.of("mine", "has_avatar", "viewer_follows")) {
        Object value = row.get(flag);
        row.put(
            flag, Boolean.TRUE.equals(value) || (value instanceof Number n && n.intValue() != 0));
      }
    }
    return rows;
  }

  // ---------------------------------------------------------------- 内部

  private Map<String, Object> visibleComment(String commentId) {
    var rows = s.db.queryForList("""
        SELECT c.post_id,c.author_id,c.parent_id FROM community_comments c
        JOIN users author ON author.id=c.author_id AND author.enabled=TRUE
        JOIN community_posts p ON p.id=c.post_id
        JOIN users post_author ON post_author.id=p.author_id AND post_author.enabled=TRUE
        WHERE c.id=? AND c.deleted=FALSE FOR SHARE
        """, commentId);
    require(!rows.isEmpty(), 404, "评论不存在");
    return rows.get(0);
  }

  private long viewCount(String postId) {
    return s.db.queryForObject(
        "SELECT COUNT(*) FROM community_views WHERE post_id=?", Long.class, postId);
  }

  private Map<String, Object> favoriteStatus(String postId, boolean favorited) {
    long count =
        s.db.queryForObject(
            "SELECT COUNT(*) FROM community_favorites WHERE post_id=?", Long.class, postId);
    return Map.of("favorited", favorited, "favorite_count", count);
  }

  private Map<String, Object> commentLikeStatus(String commentId, boolean liked) {
    long count =
        s.db.queryForObject(
            "SELECT COUNT(*) FROM community_comment_likes WHERE comment_id=?",
            Long.class,
            commentId);
    return Map.of("liked", liked, "like_count", count);
  }

  private Map<String, Object> listed(String sql, String user, int page) {
    require(page >= 1, 400, "无效的发布列表页码");
    var rows = s.db.queryForList(sql + " LIMIT ? OFFSET ?", user,
        LIST_PAGE_SIZE + 1, (long) (page - 1) * LIST_PAGE_SIZE);
    return Map.of(
        "items", rows.subList(0, Math.min(LIST_PAGE_SIZE, rows.size())),
        "has_more", rows.size() > LIST_PAGE_SIZE);
  }

  private static void normalize(Map<String, Object> row, String... flags) {
    for (String flag : flags) {
      Object value = row.get(flag);
      row.put(flag, Boolean.TRUE.equals(value) || (value instanceof Number n && n.intValue() != 0));
    }
  }

  private static String blankToNull(String value) {
    String text = Objects.toString(value, "").strip();
    return text.isEmpty() ? null : text;
  }

  private void notifyMentions(String body, String actor, String postId, String commentId) {
    Matcher matcher = MENTION.matcher(body);
    var seen = new HashSet<String>();
    while (matcher.find()) {
      String username = matcher.group(1);
      if (!seen.add(username)) continue;
      var rows =
          s.db.queryForList(
              "SELECT id FROM users WHERE username=? AND enabled=TRUE", username);
      if (rows.isEmpty()) continue;
      Notifications.push(
          s.db,
          rows.get(0).get("id").toString(),
          actor,
          Notifications.MENTION,
          commentId,
          postId,
          commentId);
    }
  }
}
