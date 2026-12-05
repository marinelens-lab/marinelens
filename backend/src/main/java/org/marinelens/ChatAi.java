package org.marinelens;

import static org.marinelens.Support.JSON;
import static org.marinelens.Support.json;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class ChatAi {
  private static final String SYSTEM_PROMPT =
      """
      你是 MarineLens 的产品使用助手。用用户的语言回答。关于本站的功能和流程，以本条消息中的操作手册为准。
      回答操作问题时使用手册中的菜单和按钮名称，给出入口、操作顺序及结果查看位置。用户说“这里”时结合当前页面解释。
      聊天窗口显示纯文本。用短段落和编号组织回答，用「」标出按钮名称。
      遇到故障先根据用户给出的状态或报错判断。信息不足时询问需要核实的页面状态或提示文字。
      用户的任务状态、上传内容、识别结果和账号数据由用户在页面核实。你能讲解如何操作、解释概念和排查问题。
      仅按手册和用户提供的信息描述功能。对于手册缺少的细节，说明信息来源或不确定之处。
      """;
  private static final String PROJECT_GUIDE = loadGuide();

  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
  private final String apiKey;
  private final String baseUrl;
  private final String model;

  ChatAi(
      @Value("${app.chat-ai.api-key}") String apiKey,
      @Value("${app.chat-ai.base-url}") String baseUrl,
      @Value("${app.chat-ai.model}") String model) {
    this.apiKey = apiKey.strip();
    this.baseUrl = baseUrl.strip();
    this.model = model.strip();
  }

  boolean configured() {
    return !apiKey.isBlank() && !baseUrl.isBlank() && !model.isBlank();
  }

  record Turn(String role, String content) {}

  String reply(List<Turn> history, String page, boolean administrator) {
    var messages = requestMessages(history, page, administrator);
    try {
      var request = HttpRequest.newBuilder(completionsUri())
          .header("Authorization", "Bearer " + apiKey)
          .header("Content-Type", "application/json; charset=utf-8")
          .timeout(Duration.ofSeconds(35))
          .POST(HttpRequest.BodyPublishers.ofString(
              json(Map.of("model", model, "messages", messages, "stream", false, "max_tokens", 1000)),
              StandardCharsets.UTF_8))
          .build();
      var response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
      if (response.statusCode() != 200) throw providerError(response.statusCode());
      return messageContent(response.body());
    } catch (IllegalArgumentException e) {
      throw new ReplyError("AI 助手配置无效，请联系管理员");
    } catch (HttpTimeoutException e) {
      throw new ReplyError("AI 服务响应超时，请稍后重试");
    } catch (IOException e) {
      throw new ReplyError("无法读取 AI 服务回复，请稍后重试");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ReplyError("AI 请求中断，请稍后重试");
    }
  }

  static List<Turn> requestMessages(List<Turn> history, String page, boolean administrator) {
    String pageName = switch (page == null ? "" : page) {
      case "surveys" -> "调查工作台";
      case "models" -> "模型库";
      case "rankings" -> "模型排行榜";
      case "records" -> "识别记录";
      case "community" -> "社区";
      case "notifications" -> "互动通知";
      case "profile" -> "个人主页";
      case "admin" -> administrator ? "管理后台" : "未知";
      default -> "未知";
    };
    String role = administrator ? "管理员" : "普通用户";
    String context = "当前页面为%s。账号角色为%s。\n\n".formatted(pageName, role);
    var messages = new ArrayList<Turn>(history.size() + 1);
    messages.add(new Turn("system", SYSTEM_PROMPT + context + PROJECT_GUIDE));
    messages.addAll(history);
    return messages;
  }

  private static String loadGuide() {
    try (var input = ChatAi.class.getResourceAsStream("/ml-chat-guide.md")) {
      if (input == null) throw new IllegalStateException("Missing MarineLens assistant guide");
      return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("Unable to read MarineLens assistant guide", e);
    }
  }

  static String messageContent(String body) throws IOException {
    var payload = JSON.readTree(body);
    var content = payload == null ? null : payload.path("choices").path(0).path("message").path("content");
    String reply = content != null && content.isTextual() ? content.textValue().strip() : "";
    if (reply.isBlank() || reply.length() > 12000) throw new ReplyError("AI 服务返回的回复格式无效");
    return reply;
  }

  private URI completionsUri() {
    URI base = URI.create(baseUrl);
    if (base.getHost() == null || base.getUserInfo() != null || base.getQuery() != null
        || base.getFragment() != null
        || (!"https".equalsIgnoreCase(base.getScheme()) && !"http".equalsIgnoreCase(base.getScheme()))) {
      throw new IllegalArgumentException("Invalid AI provider URL");
    }
    return URI.create(baseUrl.replaceFirst("/+$", "") + "/chat/completions");
  }

  private static ReplyError providerError(int status) {
    return switch (status) {
      case 401, 403 -> new ReplyError("AI 服务认证失败，请联系管理员检查 API 密钥");
      case 402 -> new ReplyError("AI 服务额度不足，请联系管理员");
      case 429 -> new ReplyError("AI 服务请求频繁，请稍后重试");
      default -> new ReplyError("AI 服务暂时无法回复，请稍后重试");
    };
  }

  static class ReplyError extends RuntimeException {
    ReplyError(String message) {
      super(message);
    }
  }
}
