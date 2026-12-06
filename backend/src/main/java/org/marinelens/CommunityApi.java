package org.marinelens;

import static org.marinelens.Support.*;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.*;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/community")
class CommunityApi {
  private static final int PAGE_SIZE = 12;
  private static final Set<String> POST_KINDS = Set.of("moment", "blog");
  private static final String POST_ROWS = """
      SELECT p.id,p.author_id,p.kind,p.title,p.body,p.created_at,u.username,
        COALESCE(NULLIF(up.display_name,''),u.username) AS author_name,
        up.avatar IS NOT NULL AS has_avatar,p.author_id=? AS mine,
        f.followed_id IS NOT NULL AS following,l.user_id IS NOT NULL AS liked,
        (SELECT COUNT(*) FROM community_likes WHERE post_id=p.id) AS like_count,
        (SELECT COUNT(*) FROM community_comments c JOIN users cu ON cu.id=c.author_id
          WHERE c.post_id=p.id AND c.deleted=FALSE AND cu.enabled=TRUE) AS comment_count,
        (SELECT COUNT(*) FROM community_favorites WHERE post_id=p.id) AS favorite_count,
        (SELECT COUNT(*) FROM community_views WHERE post_id=p.id) AS view_count,
        EXISTS(SELECT 1 FROM community_favorites WHERE post_id=p.id AND user_id=?) AS favorited
      FROM community_posts p JOIN users u ON u.id=p.author_id
      LEFT JOIN user_profiles up ON up.user_id=u.id
      LEFT JOIN community_follows f ON f.follower_id=? AND f.followed_id=u.id
      LEFT JOIN community_likes l ON l.user_id=? AND l.post_id=p.id
      WHERE u.enabled=TRUE
      """;
  private final Store s;

  CommunityApi(Store s) {
    this.s = s;
  }

  @GetMapping("/posts")
  Map<String, Object> posts(HttpServletRequest request,
      @RequestParam(defaultValue = "recommended") String feed,
      @RequestParam(defaultValue = "all") String kind,
      @RequestParam(defaultValue = "1") int page) {
    String viewer = uid(request);
    var args = new ArrayList<Object>(List.of(viewer, viewer, viewer, viewer));
    String scope = switch (feed) {
      case "recommended" -> "";
      case "following" -> " AND f.followed_id IS NOT NULL";
      case "mine" -> { args.add(viewer); yield " AND p.author_id=?"; }
      default -> throw new ApiError(400, "无效的动态列表");
    };
    String ranking = "recommended".equals(feed)
        ? "(p.created_at >= CURRENT_TIMESTAMP() - INTERVAL 7 DAY) DESC,like_count DESC,"
        : "";
    return postPage(args, scope, kind, ranking, page);
  }

  @GetMapping("/users/{id}/posts")
  Map<String, Object> authorPosts(HttpServletRequest request, @PathVariable String id,
      @RequestParam(defaultValue = "all") String kind,
      @RequestParam(defaultValue = "1") int page) {
    String viewer = uid(request);
    return postPage(new ArrayList<>(List.of(viewer, viewer, viewer, viewer, id)),
        " AND p.author_id=?", kind, "", page);
  }

  private Map<String, Object> postPage(List<Object> args, String scope, String kind, String ranking, int page) {
    require(page >= 1 && ("all".equals(kind) || POST_KINDS.contains(kind)), 400, "无效的社区筛选条件");
    String type = "";
    if (!"all".equals(kind)) {
      type = " AND p.kind=?";
      args.add(kind);
    }
    args.add(PAGE_SIZE + 1);
    args.add((long) (page - 1) * PAGE_SIZE);
    var rows = s.db.queryForList(
        POST_ROWS + scope + type + " ORDER BY " + ranking + "p.created_at DESC,p.id DESC LIMIT ? OFFSET ?",
        args.toArray());
    boolean hasMore = rows.size() > PAGE_SIZE;
    var items = rows.subList(0, Math.min(PAGE_SIZE, rows.size()));
    completePostRows(items);
    return Map.of("items", items, "has_more", hasMore);
  }

  @GetMapping("/posts/{id}")
  Map<String, Object> post(HttpServletRequest request, @PathVariable String id) {
    String viewer = uid(request);
    var rows = s.db.queryForList(POST_ROWS + " AND p.id=?", viewer, viewer, viewer, viewer, id);
    require(!rows.isEmpty(), 404, "发布不存在");
    completePostRows(rows);
    return rows.get(0);
  }

  @PostMapping(value = "/posts", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  Map<String, String> publish(HttpServletRequest request, @RequestParam String kind,
      @RequestParam(defaultValue = "") String title, @RequestParam(defaultValue = "") String body,
      @RequestParam(value = "images", required = false) List<MultipartFile> images) {
    require(POST_KINDS.contains(kind), 400, "请选择动态或博客");
    boolean blog = "blog".equals(kind);
    String postTitle = blog ? fieldText(title, 120, "博客标题") : "";
    String postBody = fieldText(body, blog ? 10_000 : 1000, blog ? "博客正文" : "动态正文");
    var files = images == null ? List.<MultipartFile>of() : images;
    require(files.size() <= 4, 400, "一条发布最多附带 4 张图片");
    require(blog ? !postTitle.isEmpty() && !postBody.isEmpty() : !postBody.isEmpty() || !files.isEmpty(),
        400, blog ? "请填写博客标题和正文" : "请填写动态内容或选择图片");
    var pictures = new ArrayList<byte[]>();
    for (var file : files) {
      require(!file.isEmpty() && file.getSize() <= 5L * 1024 * 1024, 400, "每张社区图片应在 5 MB 以内");
      try {
        pictures.add(resizedPng(decodeUpload(file.getBytes(), file.getContentType()).pixels(), 1280));
      } catch (IOException e) {
        throw new ApiError(400, "社区图片无法解码");
      }
    }
    String postId = id();
    s.tx.executeWithoutResult(tx -> {
      s.db.update("INSERT INTO community_posts(id,author_id,kind,title,body) VALUES(?,?,?,?,?)",
          postId, uid(request), kind, postTitle, postBody);
      for (int i = 0; i < pictures.size(); i++) {
        s.db.update("INSERT INTO community_images(id,post_id,position,content) VALUES(?,?,?,?)",
            id(), postId, i, pictures.get(i));
      }
    });
    return Map.of("id", postId);
  }

  @DeleteMapping("/posts/{id}")
  Map<String, Boolean> deletePost(HttpServletRequest request, @PathVariable String id) {
    require(s.db.update("DELETE FROM community_posts WHERE id=? AND author_id=?", id, uid(request)) == 1,
        404, "发布不存在");
    return Map.of("ok", true);
  }

  @GetMapping("/images/{id}")
  ResponseEntity<byte[]> image(@PathVariable String id) {
    var rows = s.db.query("""
        SELECT i.content FROM community_images i JOIN community_posts p ON p.id=i.post_id
        JOIN users u ON u.id=p.author_id WHERE i.id=? AND u.enabled=TRUE
        """, (row, index) -> row.getBytes("content"), id);
    require(!rows.isEmpty(), 404, "社区图片不存在");
    return png(rows.get(0));
  }

  @GetMapping({"/authors/{id}/avatar", "/users/{id}/avatar"})
  ResponseEntity<byte[]> authorAvatar(@PathVariable String id) {
    var rows = s.db.query("""
        SELECT up.avatar FROM user_profiles up JOIN users u ON u.id=up.user_id
        WHERE u.id=? AND u.enabled=TRUE AND up.avatar IS NOT NULL
        """, (row, index) -> row.getBytes("avatar"), id);
    require(!rows.isEmpty(), 404, "社区头像不可用");
    return png(rows.get(0));
  }

  @GetMapping("/follows")
  List<Map<String, Object>> following(HttpServletRequest request) {
    return s.db.queryForList("""
        SELECT u.id,COALESCE(NULLIF(up.display_name,''),u.username) AS name
        FROM community_follows f JOIN users u ON u.id=f.followed_id
        LEFT JOIN user_profiles up ON up.user_id=u.id
        WHERE f.follower_id=? AND u.enabled=TRUE ORDER BY name,u.id
        """, uid(request));
  }

  @PutMapping("/follows/{id}")
  Map<String, Object> follow(HttpServletRequest request, @PathVariable String id) {
    String viewer = uid(request);
    return s.tx.execute(tx -> {
      var targets = s.db.queryForList("SELECT id FROM users WHERE id=? AND enabled=TRUE FOR SHARE",
          String.class, id);
      require(!targets.isEmpty(), 404, "用户不存在或不可用");
      String target = targets.get(0);
      require(!viewer.equals(target), 400, "不能关注自己");
      s.db.update("INSERT IGNORE INTO community_follows(follower_id,followed_id) VALUES(?,?)", viewer, target);
      return followStatus(target, true);
    });
  }

  @DeleteMapping("/follows/{id}")
  Map<String, Object> unfollow(HttpServletRequest request, @PathVariable String id) {
    return s.tx.execute(tx -> {
      s.db.update("DELETE FROM community_follows WHERE follower_id=? AND followed_id=?", uid(request), id);
      return followStatus(id, false);
    });
  }

  private Map<String, Object> followStatus(String id, boolean following) {
    long followers = s.db.queryForObject("""
        SELECT COUNT(*) FROM community_follows f JOIN users follower ON follower.id=f.follower_id
        WHERE f.followed_id=? AND follower.enabled=TRUE
        """, Long.class, id);
    return Map.of("following", following, "followers", followers);
  }

  @PutMapping("/posts/{id}/like")
  Map<String, Object> like(HttpServletRequest request, @PathVariable String id) {
    return s.tx.execute(tx -> {
      String author = visiblePostAuthor(s, id, true);
      int changed = s.db.update(
          "INSERT IGNORE INTO community_likes(post_id,user_id) VALUES(?,?)", id, uid(request));
      if (changed == 1) {
        Notifications.push(s.db, author, uid(request), Notifications.LIKE, id, id, null);
      }
      return likeStatus(id, true);
    });
  }

  @DeleteMapping("/posts/{id}/like")
  Map<String, Object> unlike(HttpServletRequest request, @PathVariable String id) {
    return s.tx.execute(tx -> {
      visiblePostAuthor(s, id, true);
      s.db.update("DELETE FROM community_likes WHERE post_id=? AND user_id=?", id, uid(request));
      return likeStatus(id, false);
    });
  }

  static String visiblePostAuthor(Store store, String postId, boolean lock) {
    var authors = store.db.queryForList("""
        SELECT p.author_id FROM community_posts p JOIN users u ON u.id=p.author_id
        WHERE p.id=? AND u.enabled=TRUE
        """ + (lock ? " FOR SHARE" : ""), String.class, postId);
    require(!authors.isEmpty(), 404, "发布不存在");
    return authors.get(0);
  }

  private Map<String, Object> likeStatus(String postId, boolean liked) {
    long count = s.db.queryForObject("SELECT COUNT(*) FROM community_likes WHERE post_id=?", Long.class, postId);
    return Map.of("liked", liked, "like_count", count);
  }

  private void completePostRows(List<Map<String, Object>> items) {
    if (items.isEmpty()) return;
    Object[] postIds = items.stream().map(post -> post.get("id")).toArray();
    String placeholders = String.join(",", Collections.nCopies(postIds.length, "?"));
    var groups = new HashMap<Object, List<String>>();
    for (var image : s.db.queryForList("SELECT id,post_id FROM community_images WHERE post_id IN ("
        + placeholders + ") ORDER BY post_id,position", postIds)) {
      groups.computeIfAbsent(image.get("post_id"), unused -> new ArrayList<>()).add(image.get("id").toString());
    }
    for (var post : items) {
      post.put("image_ids", groups.getOrDefault(post.get("id"), List.of()));
      for (String flag : List.of("mine", "following", "liked", "has_avatar", "favorited")) {
        Object value = post.get(flag);
        post.put(flag, Boolean.TRUE.equals(value) || (value instanceof Number n && n.intValue() != 0));
      }
    }
  }

  private static ResponseEntity<byte[]> png(byte[] bytes) {
    return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.noStore()).body(bytes);
  }
}
