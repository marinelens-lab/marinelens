package org.marinelens;

import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ContactApi {
  private final Store s;

  ContactApi(Store s) {
    this.s = s;
  }

  @GetMapping("/api/contact/admins")
  ResponseEntity<List<Map<String, Object>>> admins() {
    var rows = s.db.queryForList("""
        SELECT u.id,COALESCE(NULLIF(up.display_name,''),u.username) AS name,
          c.phone,c.wechat,c.qq,c.note
        FROM admin_contacts c JOIN users u ON u.id=c.user_id
        LEFT JOIN user_profiles up ON up.user_id=u.id
        WHERE u.enabled=TRUE AND u.account_role='ADMIN' AND (c.phone<>'' OR c.wechat<>'' OR c.qq<>'')
        ORDER BY name,u.id
        """);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rows);
  }
}
