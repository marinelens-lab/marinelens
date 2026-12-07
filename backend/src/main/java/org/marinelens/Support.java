package org.marinelens;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.*;
import java.util.*;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

final class Support {
  static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
  static final List<String> EN =
      List.of(
          "holothurian",
          "echinus",
          "scallop",
          "starfish",
          "fish",
          "corals",
          "diver",
          "cuttlefish",
          "turtle",
          "jellyfish");
  static final List<String> ZH =
      List.of("海参", "海胆", "扇贝", "海星", "鱼类", "珊瑚", "潜水员", "乌贼/墨鱼", "海龟", "水母");

  static String id() {
    return UUID.randomUUID().toString();
  }

  static String json(Object o) {
    try {
      return JSON.writeValueAsString(o);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  static Map<String, Object> obj(Object s) {
    try {
      return JSON.readValue(s.toString(), new TypeReference<>() {});
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  static List<Map<String, Object>> boxes(Object s) {
    try {
      return JSON.readValue(s.toString(), new TypeReference<>() {});
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  static MessageDigest sha256Digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static String hash(byte[] b) {
    return HexFormat.of().formatHex(sha256Digest().digest(b));
  }

  static String hash(String s) {
    return hash(s.getBytes(StandardCharsets.UTF_8));
  }

  static byte[] hmacSha256(byte[] key, String message) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      return mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  static String uid(HttpServletRequest r) {
    return (String) r.getAttribute("uid");
  }

  static void require(boolean b, int status, String m) {
    if (!b) throw new ApiError(status, m);
  }

  static double number(Object o) {
    return ((Number) o).doubleValue();
  }

  record DecodedImage(String format, BufferedImage pixels) {}
  record ImageHeader(String format, int width, int height) {}

  private static ImageHeader imageHeader(ImageReader reader, String contentType)
      throws IOException {
    int width = reader.getWidth(0), height = reader.getHeight(0);
    require(width > 0 && height > 0 && (long) width * height <= 25_000_000,
        400, "图片像素总数不能超过 2500 万");
    String format = reader.getFormatName().toLowerCase(Locale.ROOT);
    require(Set.of("jpeg", "png").contains(format), 400, "实际图片格式无效");
    require((format.equals("jpeg") ? "image/jpeg" : "image/png").equals(contentType),
        400, "图片格式与文件内容不一致");
    return new ImageHeader(format, width, height);
  }

  static ImageHeader inspectUpload(byte[] data, String contentType) throws IOException {
    try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
      var readers = ImageIO.getImageReaders(in);
      require(readers.hasNext(), 400, "无法解码图片");
      var reader = readers.next();
      try {
        reader.setInput(in, true, true);
        return imageHeader(reader, contentType);
      } finally {
        reader.dispose();
      }
    }
  }

  static DecodedImage decodeUpload(byte[] data, String contentType) throws IOException {
    try (var in = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
      var readers = ImageIO.getImageReaders(in);
      require(readers.hasNext(), 400, "无法解码图片");
      var reader = readers.next();
      try {
        reader.setInput(in);
        var header = imageHeader(reader, contentType);
        var pixels = reader.read(0);
        require(pixels != null, 400, "图片损坏");
        return new DecodedImage(header.format(), pixels);
      } finally {
        reader.dispose();
      }
    }
  }

  static void verifyStoredImage(Path path, String format, int width, int height) throws IOException {
    String error = "图片处理失败，请重试";
    try (var in = ImageIO.createImageInputStream(path.toFile())) {
      var readers = ImageIO.getImageReaders(in);
      require(readers.hasNext(), 502, error);
      var reader = readers.next();
      try {
        reader.setInput(in, true, true);
        require(format.equalsIgnoreCase(reader.getFormatName())
            && width == reader.getWidth(0) && height == reader.getHeight(0), 502, error);
      } finally {
        reader.dispose();
      }
    }
  }

  static byte[] resizedPng(BufferedImage image, int maxSide) throws IOException {
    double scale = Math.min(1, (double) maxSide / Math.max(image.getWidth(), image.getHeight()));
    int width = Math.max(1, (int) Math.round(image.getWidth() * scale));
    int height = Math.max(1, (int) Math.round(image.getHeight() * scale));
    var resized = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    var graphics = resized.createGraphics();
    try {
      graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
      graphics.drawImage(image, 0, 0, width, height, null);
    } finally {
      graphics.dispose();
    }
    var bytes = new ByteArrayOutputStream();
    ImageIO.write(resized, "png", bytes);
    return bytes.toByteArray();
  }

  static String fieldText(String value, int limit, String label) {
    String entered = Objects.toString(value, "").strip();
    require(entered.length() <= limit, 400, label + "最多 " + limit + " 个字符");
    return entered;
  }

  static String phoneNumber(String value) {
    String phone = fieldText(value, 32, "手机号").replaceAll("[\\s()-]", "");
    require(phone.isEmpty() || phone.matches("\\+?[0-9]{6,15}"), 400, "手机号格式无效");
    return phone;
  }

  static String qqNumber(String value) {
    String qq = fieldText(value, 20, "QQ 号");
    require(qq.isEmpty() || qq.matches("[0-9]{5,20}"), 400, "QQ 号应为 5–20 位数字");
    return qq;
  }

  static String password(String plain, String salt) {
    try {
      return Base64.getEncoder()
          .encodeToString(
              SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                  .generateSecret(
                      new PBEKeySpec(
                          plain.toCharArray(), Base64.getDecoder().decode(salt), 210000, 256))
                  .getEncoded());
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  static String newPassword(String p) {
    byte[] salt = new byte[16];
    new SecureRandom().nextBytes(salt);
    String s = Base64.getEncoder().encodeToString(salt);
    return s + ":" + password(p, s);
  }

  static boolean validUsername(String username) {
    return username != null && username.matches("[\\p{L}\\p{N}_-]{3,40}");
  }

  static boolean validPassword(String password) {
    return password != null && password.length() >= 8 && password.length() <= 128;
  }

  static boolean verify(String p, String stored) {
    String[] s = stored.split(":");
    return MessageDigest.isEqual(
        password(p, s[0]).getBytes(StandardCharsets.UTF_8), s[1].getBytes(StandardCharsets.UTF_8));
  }
}

class ApiError extends RuntimeException {
  final int status;

  ApiError(int status, String message) {
    super(message);
    this.status = status;
  }
}

@RestControllerAdvice
class ApiErrors {
  @ExceptionHandler(ApiError.class)
  ResponseEntity<?> api(ApiError e) {
    return ResponseEntity.status(e.status)
        .body(Map.of("error", e.getMessage(), "status", e.status));
  }

  @ExceptionHandler({
    org.springframework.web.bind.MissingServletRequestParameterException.class,
    org.springframework.http.converter.HttpMessageNotReadableException.class,
    IllegalArgumentException.class,
    java.time.DateTimeException.class
  })
  ResponseEntity<?> bad(Exception e) {
    return ResponseEntity.badRequest().body(Map.of("error", "请求字段或格式无效", "status", 400));
  }

  @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
  ResponseEntity<?> large(Exception e) {
    return ResponseEntity.status(413).body(Map.of("error", "上传超过请求限制", "status", 413));
  }

  @ExceptionHandler(org.springframework.dao.DuplicateKeyException.class)
  ResponseEntity<?> duplicate(Exception e) {
    return ResponseEntity.status(409).body(Map.of("error", "记录已存在或版本冲突", "status", 409));
  }
}
