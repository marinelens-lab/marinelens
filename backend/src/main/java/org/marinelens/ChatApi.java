package org.marinelens;

import static org.marinelens.Support.require;
import static org.marinelens.Support.uid;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/chat")
class ChatApi {
  private final ChatService chat;

  ChatApi(ChatService chat) {
    this.chat = chat;
  }

  @GetMapping("/overview")
  ResponseEntity<ChatService.Overview> overview(
      HttpServletRequest request, @RequestParam(defaultValue = "personal") String mode) {
    boolean support = "support".equals(mode);
    require(support || "personal".equals(mode), 400, "聊天模式无效");
    if (support) require(isAdmin(request), 403, "需要管理员权限");
    return noStore(chat.overview(uid(request), support));
  }

  @GetMapping("/users")
  ResponseEntity<List<ChatService.SearchResult>> users(
      HttpServletRequest request, @RequestParam(defaultValue = "") String q) {
    return noStore(chat.search(uid(request), q));
  }

  record FriendBody(String userId) {}

  @PostMapping("/friend-requests")
  Map<String, Boolean> addFriend(HttpServletRequest request, @RequestBody FriendBody body) {
    chat.requestFriend(uid(request), body.userId());
    return Map.of("ok", true);
  }

  @PostMapping("/friend-requests/{id}/accept")
  Map<String, Boolean> accept(HttpServletRequest request, @PathVariable long id) {
    chat.decideRequest(uid(request), id, true);
    return Map.of("ok", true);
  }

  @PostMapping("/friend-requests/{id}/reject")
  Map<String, Boolean> reject(HttpServletRequest request, @PathVariable long id) {
    chat.decideRequest(uid(request), id, false);
    return Map.of("ok", true);
  }

  @DeleteMapping("/friends/{userId}")
  Map<String, Boolean> removeFriend(HttpServletRequest request, @PathVariable String userId) {
    chat.removeFriend(uid(request), userId);
    return Map.of("ok", true);
  }

  @GetMapping("/contacts/{id}/messages")
  ResponseEntity<ChatService.History> history(
      HttpServletRequest request, @PathVariable String id,
      @RequestParam(required = false) Long before, @RequestParam(defaultValue = "40") int limit) {
    return noStore(chat.history(uid(request), isAdmin(request), id, before, limit));
  }

  record SendBody(String text, String page) {}

  @PostMapping("/contacts/{id}/messages")
  ChatService.SendResult send(HttpServletRequest request, @PathVariable String id, @RequestBody SendBody body) {
    return chat.send(uid(request), isAdmin(request), id, body.text(), body.page());
  }

  record ReadBody(Long throughId) {}

  @PostMapping("/contacts/{id}/read")
  Map<String, Boolean> read(HttpServletRequest request, @PathVariable String id, @RequestBody ReadBody body) {
    chat.markRead(uid(request), isAdmin(request), id, body.throughId());
    return Map.of("ok", true);
  }

  private static boolean isAdmin(HttpServletRequest request) {
    return "ADMIN".equals(request.getAttribute("role"));
  }

  private static <T> ResponseEntity<T> noStore(T body) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
  }
}
