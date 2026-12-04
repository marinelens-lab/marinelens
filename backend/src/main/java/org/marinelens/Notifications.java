package org.marinelens;

import static org.marinelens.Support.*;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 互动通知的统一入口。
 *
 * <p>去重键是 (recipient, actor, type, target)，所以同一个人的同一次点赞取消再点赞不会反复刷通知；
 * 不同的人点赞同一条内容各自生成一条，前端可以合并显示为「A 等 3 人」。
 */
final class Notifications {
  static final String LIKE = "like";
  static final String COMMENT_LIKE = "comment_like";
  static final String REPLY = "reply";
  static final String MENTION = "mention";

  private Notifications() {}

  static void push(
      JdbcTemplate db,
      String recipient,
      String actor,
      String type,
      String target,
      String postId,
      String commentId) {
    if (recipient == null || actor == null || recipient.equals(actor)) return;
    db.update(
        """
        INSERT IGNORE INTO community_notifications
          (id,recipient_id,actor_id,type,target,post_id,comment_id)
        VALUES(?,?,?,?,?,?,?)
        """,
        id(),
        recipient,
        actor,
        type,
        target == null ? "" : target,
        postId,
        commentId);
  }
}
