package org.marinelens;

import static org.marinelens.Support.*;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.servlet.http.HttpServletRequest;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/profile")
class ProfileApi {
  private final Store s;

  ProfileApi(Store s) {
    this.s = s;
  }

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record Details(String displayName, String signature, String bio, String phone, String wechat, String qq) {}

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record Profile(String username, String displayName, String signature, String bio, String phone,
                 String wechat, String qq, boolean hasAvatar) {}

  @GetMapping
  ResponseEntity<Profile> profile(HttpServletRequest request) {
    String username = request.getAttribute("username").toString();
    var profiles = s.db.query(
        "SELECT display_name,signature,bio,phone,wechat,qq,avatar IS NOT NULL AS has_avatar"
            + " FROM user_profiles WHERE user_id=?",
        (row, index) -> new Profile(username, row.getString("display_name"), row.getString("signature"),
            row.getString("bio"), row.getString("phone"), row.getString("wechat"), row.getString("qq"),
            row.getBoolean("has_avatar")),
        uid(request));
    var profile = profiles.isEmpty() ? new Profile(username, "", "", "", "", "", "", false) : profiles.get(0);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profile);
  }

  @PutMapping
  ResponseEntity<Profile> updateProfile(HttpServletRequest request, @RequestBody Details details) {
    String displayName = fieldText(details.displayName(), 60, "昵称");
    String signature = fieldText(details.signature(), 160, "个性签名");
    String bio = fieldText(details.bio(), 1000, "个人介绍");
    String phone = phoneNumber(details.phone());
    String wechat = fieldText(details.wechat(), 40, "微信号");
    String qq = qqNumber(details.qq());
    s.db.update("""
        INSERT INTO user_profiles(user_id,display_name,signature,bio,phone,wechat,qq)
        VALUES(?,?,?,?,?,?,?) AS incoming
        ON DUPLICATE KEY UPDATE display_name=incoming.display_name,signature=incoming.signature,
          bio=incoming.bio,phone=incoming.phone,wechat=incoming.wechat,qq=incoming.qq
        """, uid(request), displayName, signature, bio, phone, wechat, qq);
    return profile(request);
  }

  @GetMapping("/avatar")
  ResponseEntity<byte[]> avatar(HttpServletRequest request) {
    var rows = s.db.query("SELECT avatar FROM user_profiles WHERE user_id=? AND avatar IS NOT NULL",
        (row, index) -> row.getBytes("avatar"), uid(request));
    require(!rows.isEmpty(), 404, "还未上传头像");
    return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.noStore())
        .body(rows.get(0));
  }

  @PostMapping(value = "/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  Map<String, Boolean> uploadAvatar(HttpServletRequest request, @RequestParam("file") MultipartFile file)
      throws IOException {
    require(!file.isEmpty() && file.getSize() <= 5L * 1024 * 1024, 400, "请选择 5 MB 内的头像图片");
    BufferedImage image;
    try {
      image = decodeUpload(file.getBytes(), file.getContentType()).pixels();
    } catch (IOException e) {
      throw new ApiError(400, "头像图片无法解码");
    }

    s.db.update("""
        INSERT INTO user_profiles(user_id,avatar) VALUES(?,?) AS incoming
        ON DUPLICATE KEY UPDATE avatar=incoming.avatar
        """, uid(request), resizedPng(image, 512));
    return Map.of("has_avatar", true);
  }

  @DeleteMapping("/avatar")
  Map<String, Boolean> removeAvatar(HttpServletRequest request) {
    s.db.update("UPDATE user_profiles SET avatar=NULL WHERE user_id=?", uid(request));
    return Map.of("has_avatar", false);
  }

}
