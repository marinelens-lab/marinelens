package org.marinelens;

import static org.marinelens.Support.*;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.servlet.http.HttpServletRequest;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/profile")
class ProfileApi {
  private static final Set<String> GENDERS = Set.of("", "male", "female", "other");
  private final Store s;
  private final EmailVerification emails;

  ProfileApi(Store s, EmailVerification emails) {
    this.s = s;
    this.emails = emails;
  }

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record Details(String displayName, String signature, String bio, String phone, String wechat,
                 String qq, String gender, String region) {}

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record Profile(String username, String displayName, String signature, String bio, String email,
                 String phone, String wechat, String qq, String gender, String region, boolean hasAvatar) {}

  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record PublicProfile(String username, String displayName, String signature, String bio,
                       String gender, String region, boolean hasAvatar) {}

  @GetMapping("/users/{id}")
  ResponseEntity<PublicProfile> publicProfile(@PathVariable String id) {
    var profiles = s.db.query("""
        SELECT u.username,COALESCE(up.display_name,'') AS display_name,
          COALESCE(up.signature,'') AS signature,COALESCE(up.bio,'') AS bio,
          COALESCE(up.gender,'') AS gender,COALESCE(up.region,'') AS region,
          up.avatar IS NOT NULL AS has_avatar
        FROM users u LEFT JOIN user_profiles up ON up.user_id=u.id
        WHERE u.id=? AND u.enabled=TRUE
        """, (row, index) -> new PublicProfile(row.getString("username"), row.getString("display_name"),
        row.getString("signature"), row.getString("bio"), row.getString("gender"),
        row.getString("region"), row.getBoolean("has_avatar")), id);
    require(!profiles.isEmpty(), 404, "用户不存在或不可用");
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profiles.get(0));
  }

  @GetMapping
  ResponseEntity<Profile> profile(HttpServletRequest request) {
    var profiles = s.db.query("""
        SELECT u.username,COALESCE(u.bound_email,'') AS email,COALESCE(up.phone,'') AS phone,
          COALESCE(up.display_name,'') AS display_name,COALESCE(up.signature,'') AS signature,
          COALESCE(up.bio,'') AS bio,COALESCE(up.wechat,'') AS wechat,COALESCE(up.qq,'') AS qq,
          COALESCE(up.gender,'') AS gender,COALESCE(up.region,'') AS region,
          up.avatar IS NOT NULL AS has_avatar
        FROM users u LEFT JOIN user_profiles up ON up.user_id=u.id
        WHERE u.id=? AND u.enabled=TRUE
        """, (row, index) -> new Profile(row.getString("username"), row.getString("display_name"),
            row.getString("signature"), row.getString("bio"), row.getString("email"), row.getString("phone"),
            row.getString("wechat"), row.getString("qq"), row.getString("gender"),
            row.getString("region"), row.getBoolean("has_avatar")), uid(request));
    require(!profiles.isEmpty(), 401, "登录已失效");
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profiles.get(0));
  }

  @PostMapping("/email/code")
  ResponseEntity<Map<String, Object>> emailCode(
      HttpServletRequest request,
      @RequestBody Map<String, String> body,
      @RequestHeader(name = "X-Email-Test", defaultValue = "false") boolean testOnly) {
    var result = emails.sendCode(body.get("email"), request.getRemoteAddr(), uid(request), testOnly);
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
  }

  @PutMapping("/email")
  ResponseEntity<Profile> bindEmail(HttpServletRequest request, @RequestBody Map<String, String> body) {
    String userId = uid(request);
    emails.withVerifiedEmail(body.get("email"), body.get("code"), userId, email -> {
      int updated = s.db.update("UPDATE users SET bound_email=? WHERE id=? AND enabled=TRUE", email, userId);
      require(updated == 1, 401, "登录已失效");
    });
    return profile(request);
  }

  @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<Profile> updateProfile(HttpServletRequest request, @RequestBody Details details) {
    saveDetails(uid(request), details);
    return profile(request);
  }

  @PutMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  ResponseEntity<Profile> updateProfileWithAvatar(
      HttpServletRequest request, @RequestPart("details") Details details,
      @RequestPart(value = "avatar", required = false) MultipartFile file,
      @RequestParam(name = "remove_avatar", defaultValue = "false") boolean removeAvatar)
      throws IOException {
    require(file == null || !removeAvatar, 400, "请选择上传或移除头像");
    byte[] avatar = file == null ? null : avatarBytes(file);
    String userId = uid(request);
    return s.tx.execute(tx -> {
      saveDetails(userId, details);
      if (avatar != null || removeAvatar) {
        s.db.update("UPDATE user_profiles SET avatar=? WHERE user_id=?", avatar, userId);
      }
      return profile(request);
    });
  }

  private void saveDetails(String userId, Details details) {
    String displayName = fieldText(details.displayName(), 60, "昵称");
    String signature = fieldText(details.signature(), 160, "个性签名");
    String bio = fieldText(details.bio(), 1000, "个人介绍");
    String phone = details.phone() == null ? null : phoneNumber(details.phone());
    String wechat = fieldText(details.wechat(), 40, "微信号");
    String qq = qqNumber(details.qq());
    String gender = details.gender();
    require(gender == null || GENDERS.contains(gender), 400, "性别选项无效");
    String region = details.region() == null ? null : fieldText(details.region(), 80, "所在地区");
    s.db.update("""
        INSERT INTO user_profiles(user_id,display_name,signature,bio,phone,wechat,qq,gender,region)
        VALUES(?,?,?,?,COALESCE(?,''),?,?,COALESCE(?,''),COALESCE(?,'')) AS incoming
        ON DUPLICATE KEY UPDATE display_name=incoming.display_name,signature=incoming.signature,
          bio=incoming.bio,phone=COALESCE(?,user_profiles.phone),wechat=incoming.wechat,qq=incoming.qq,
          gender=COALESCE(?,user_profiles.gender),region=COALESCE(?,user_profiles.region)
        """, userId, displayName, signature, bio, phone, wechat, qq, gender, region, phone, gender, region);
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
    s.db.update("""
        INSERT INTO user_profiles(user_id,avatar) VALUES(?,?) AS incoming
        ON DUPLICATE KEY UPDATE avatar=incoming.avatar
        """, uid(request), avatarBytes(file));
    return Map.of("has_avatar", true);
  }

  private static byte[] avatarBytes(MultipartFile file) throws IOException {
    require(!file.isEmpty() && file.getSize() <= 5L * 1024 * 1024, 400, "请选择 5 MB 内的头像图片");
    BufferedImage image;
    try {
      image = decodeUpload(file.getBytes(), file.getContentType()).pixels();
    } catch (IOException e) {
      throw new ApiError(400, "头像图片无法解码");
    }

    return resizedPng(image, 512);
  }

  @DeleteMapping("/avatar")
  Map<String, Boolean> removeAvatar(HttpServletRequest request) {
    s.db.update("UPDATE user_profiles SET avatar=NULL WHERE user_id=?", uid(request));
    return Map.of("has_avatar", false);
  }

}
