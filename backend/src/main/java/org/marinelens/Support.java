package org.marinelens;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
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

  static String hash(byte[] b) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  static String hash(String s) {
    return hash(s.getBytes(StandardCharsets.UTF_8));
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
