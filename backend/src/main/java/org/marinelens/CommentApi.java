package org.marinelens;

import static org.marinelens.Support.*;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
  private static final int MAX_LIST = 30;
  private static final Pattern MENTION = Pattern.compile("@([\\p{L}\\p{N}_-]{3,40})");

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
    require(postVisible(id), 404, "发布不存在");
    var rows =
        s.db.queryForList(
            """
            SELECT c.id,c.author_id,c.parent_id,c.body,c.deleted,c.created_at,
              COALESCE(NULLIF(up.display_name,''),u.username) AS author_name,
              up.avatar IS NOT NULL AS has_avatar,
              c.author_id=? AS mine,
              l.user_id IS NOT NULL AS liked,
              (SELECT COUNT(*) FROM community_comment_likes WHERE comment_id=c.id) AS like_count
            FROM community_comments c
            JOIN users u ON u.id=c.author_id
            LEFT JOIN user_profiles up ON up.user_id=u.id
            LEFT JOIN community_comment_likes l ON l.user_id=? AND l.comment_id=c.id
            WHERE c.post_id=? AND u.enabled=TRUE
            ORDER BY c.created_at,c.id
            """,
            viewer,
            viewer,
            id);

    var byParent = new HashMap<String, List<Map<String, Object>>>();
    var roots = new ArrayList<Map<String, Object>>();
    for (var row : rows) {
      normalize(row, "mine", "liked", "has_avatar", "deleted");
      if (Boolean.TRUE.equals(row.get("deleted"))) row.put("body", "");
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
    require(postVisible(id), 404, "发布不存在");

    String author = uid(request);
    String postAuthor =
        s.db.queryForObject(
            "SELECT author_id FROM community_posts WHERE id=?", String.class, id);

    String parentId = blankToNull(draft.parentId());
    String rootId = null;
    if (parentId != null) {
      var parent =
          s.db.queryForList(
              "SELECT id,post_id,parent_id FROM community_comments WHERE id=? AND deleted=FALSE",
              parentId);
      require(!parent.isEmpty(), 404, "被回复的评论不存在");
      require(id.equals(parent.get(0).get("post_id")), 400, "评论不属于这条发布");
      // 只保留两级：回复的回复统一挂到根评论下
      Object grand = parent.get(0).get("parent_id");
      rootId = grand == null ? parentId : grand.toString();
    }

    String commentId = id();
    String finalRoot = rootId;
    s.tx.executeWithoutResult(
        tx -> {
          s.db.update(
              "INSERT INTO community_comments(id,post_id,author_id,parent_id,body) VALUES(?,?,?,?,?)",
              commentId, id, author, finalRoot, body);
          if (finalRoot != null) {
            String replied =
                s.db.queryForObject(
                    "SELECT author_id FROM community_comments WHERE id=?", String.class, finalRoot);
            Notifications.push(
                s.db, replied, author, Notifications.REPLY, finalRoot, id, commentId);
          } else {
            Notifications.push(s.db, postAuthor, author, Notifications.REPLY, id, id, commentId);
          }
          notifyMentions(body, author, id, commentId);
        });
    return Map.of("id", commentId);
  }

  @DeleteMapping("/comments/{id}")
  Map<String, Boolean> deleteComment(HttpServletRequest request, @PathVariable String id) {
    var rows =
        s.db.queryForList(
            "SELECT post_id,parent_id,author_id FROM community_comments WHERE id=?", id);
    require(!rows.isEmpty(), 404, "评论不存在");
    require(uid(request).equals(rows.get(0).get("author_id")), 403, "只能删除自己的评论");
    // 软删除自己和直接回复，保留楼层结构
    s.db.update(
        "UPDATE community_comments SET deleted=TRUE,body='' WHERE id=? OR parent_id=?", id, id);
    return Map.of("ok", true);
  }

  @PutMapping("/comments/{id}/like")
  Map<String, Object> likeComment(HttpServletRequest request, @PathVariable String id) {
    var rows =
        s.db.queryForList(
            "SELECT c.post_id,c.author_id FROM community_comments c"
                + " WHERE c.id=? AND c.deleted=FALSE",
            id);
    require(!rows.isEmpty(), 404, "评论不存在");
    s.db.update(
        "INSERT IGNORE INTO community_comment_likes(comment_id,user_id) VALUES(?,?)",
        id, uid(request));
    Notifications.push(
        s.db,
        rows.get(0).get("author_id").toString(),
        uid(request),
        Notifications.COMMENT_LIKE,
        id,
        rows.get(0).get("post_id").toString(),
        id);
    return commentLikeStatus(id, true);
  }

  @DeleteMapping("/comments/{id}/like")
  Map<String, Object> unlikeComment(HttpServletRequest request, @PathVariable String id) {
    s.db.update(
        "DELETE FROM community_comment_likes WHERE comment_id=? AND user_id=?", id, uid(request));
    return commentLikeStatus(id, false);
  }

  // ---------------------------------------------------------------- 收藏

  @PutMapping("/posts/{id}/favorite")
  Map<String, Object> favorite(HttpServletRequest request, @PathVariable String id) {
    require(postVisible(id), 404, "发布不存在");
    s.db.update(
        "INSERT IGNORE INTO community_favorites(post_id,user_id) VALUES(?,?)", id, uid(request));
    return favoriteStatus(id, true);
  }

  @DeleteMapping("/posts/{id}/favorite")
  Map<String, Object> unfavorite(HttpServletRequest request, @PathVariable String id) {
    s.db.update(
        "DELETE FROM community_favorites WHERE post_id=? AND user_id=?", id, uid(request));
    return favoriteStatus(id, false);
  }

  // ---------------------------------------------------------------- 阅读量

  /**
   * 记录一次阅读。主键 (post_id,user_id) 保证同一账号只计一次，作者本人不计入。
   */
  @PostMapping("/posts/{id}/view")
  Map<String, Object> view(HttpServletRequest request, @PathVariable String id) {
    var rows =
        s.db.queryForList("SELECT author_id FROM community_posts WHERE id=?", id);
    require(!rows.isEmpty(), 404, "发布不存在");
    if (!uid(request).equals(rows.get(0).get("author_id"))) {
      s.db.update(
          "INSERT IGNORE INTO community_views(post_id,user_id) VALUES(?,?)", id, uid(request));
    }
    return Map.of("views", viewCount(id));
  }

  // ---------------------------------------------------------------- 我的列表

  @GetMapping("/me/favorites")
  Map<String, Object> myFavorites(HttpServletRequest request) {
    return listed(
        """
        SELECT p.id,p.author_id,p.kind,p.title,p.body,p.created_at,
          COALESCE(NULLIF(up.display_name,''),u.username) AS author_name,
          (SELECT COUNT(*) FROM community_likes WHERE post_id=p.id) AS like_count,
          (SELECT COUNT(*) FROM community_comments WHERE post_id=p.id AND deleted=FALSE) AS comment_count,
          (SELECT COUNT(*) FROM community_views WHERE post_id=p.id) AS view_count
        FROM community_favorites fv
        JOIN community_posts p ON p.id=fv.post_id
        JOIN users u ON u.id=p.author_id
        LEFT JOIN user_profiles up ON up.user_id=u.id
        WHERE fv.user_id=? AND u.enabled=TRUE
        ORDER BY fv.created_at DESC
        LIMIT ?
        """,
        uid(request),
        MAX_LIST);
  }

  @GetMapping("/me/liked")
  Map<String, Object> myLiked(HttpServletRequest request) {
    return listed(
        """
        SELECT p.id,p.author_id,p.kind,p.title,p.body,p.created_at,
          COALESCE(NULLIF(up.display_name,''),u.username) AS author_name,
          (SELECT COUNT(*) FROM community_likes WHERE post_id=p.id) AS like_count,
          (SELECT COUNT(*) FROM community_comments WHERE post_id=p.id AND deleted=FALSE) AS comment_count,
          (SELECT COUNT(*) FROM community_views WHERE post_id=p.id) AS view_count
        FROM community_likes lk
        JOIN community_posts p ON p.id=lk.post_id
        JOIN users u ON u.id=p.author_id
        LEFT JOIN user_profiles up ON up.user_id=u.id
        WHERE lk.user_id=? AND u.enabled=TRUE
        ORDER BY p.created_at DESC
        LIMIT ?
        """,
        uid(request),
        MAX_LIST);
  }

  // ---------------------------------------------------------------- 个人主页统计

  @GetMapping("/users/{id}/stats")
  Map<String, Object> stats(@PathVariable String id) {
    long following =
        s.db.queryForObject(
            "SELECT COUNT(*) FROM community_follows WHERE follower_id=?", Long.class, id);
    long followers =
        s.db.queryForObject(
            "SELECT COUNT(*) FROM community_follows WHERE followed_id=?", Long.class, id);
    long posts =
        s.db.queryForObject(
            "SELECT COUNT(*) FROM community_posts WHERE author_id=?", Long.class, id);
    long views =
        s.db.queryForObject(
            """
            SELECT COUNT(*) FROM community_views v
            JOIN community_posts p ON p.id=v.post_id WHERE p.author_id=?
            """,
            Long.class,
            id);
    return Map.of(
        "following", following,
        "followers", followers,
        "posts", posts,
        "views", views);
  }

  // ---------------------------------------------------------------- 内部

  private boolean postVisible(String postId) {
    return !s.db
        .queryForList(
            """
            SELECT p.id FROM community_posts p JOIN users u ON u.id=p.author_id
            WHERE p.id=? AND u.enabled=TRUE
            """,
            postId)
        .isEmpty();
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

  private Map<String, Object> listed(String sql, Object... args) {
    var items = s.db.queryForList(sql, args);
    for (var item : items) normalize(item, "like_count", "comment_count", "view_count");
    return Map.of("items", items);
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
