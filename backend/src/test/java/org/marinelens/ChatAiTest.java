package org.marinelens;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class ChatAiTest {
  @Test
  void includesTheCurrentPageAndHandbookBeforeTheConversation() {
    var history = List.of(new ChatAi.Turn("user", "我在这里如何开始？"));
    var messages = ChatAi.requestMessages(history, "surveys", false);

    assertEquals("system", messages.get(0).role());
    assertTrue(messages.get(0).content().contains("当前页面为调查工作台。账号角色为普通用户。"));
    assertTrue(messages.get(0).content().contains("新建调查"));
    assertTrue(messages.get(0).content().contains("点「获取验证码」"));
    assertTrue(messages.get(0).content().contains("填入「邮箱验证码」，再点「注册账户」"));
    assertTrue(messages.get(0).content().contains("校验并启用权重"));
    assertEquals(history, messages.subList(1, messages.size()));
  }

  @Test
  void onlyPassesRecognizedPagesPermittedForTheAccountRole() {
    String externalInput = "任意页面内容_验证字符串";
    var unknown = ChatAi.requestMessages(List.of(), externalInput, false).get(0).content();
    var ordinary = ChatAi.requestMessages(List.of(), "admin", false).get(0).content();
    var administrator = ChatAi.requestMessages(List.of(), "admin", true).get(0).content();

    assertTrue(unknown.contains("当前页面为未知。"));
    assertFalse(unknown.contains(externalInput));
    assertTrue(ordinary.contains("当前页面为未知。账号角色为普通用户。"));
    assertTrue(administrator.contains("当前页面为管理后台。账号角色为管理员。"));
  }

  @Test
  void readsOnlyTheAssistantReply() throws Exception {
    assertEquals("这是可显示的回复。", ChatAi.messageContent("""
        {"choices":[{"message":{"role":"assistant","content":" 这是可显示的回复。 ",
          "reasoning_content":"内部推理内容"}}]}
        """));
  }

  @Test
  void rejectsResponsesWithNoDisplayableContent() {
    for (var response : new String[] {"", "{}", "{\"choices\":[]}",
        "{\"choices\":[{\"message\":{\"content\":null}}]}"}) {
      assertThrows(ChatAi.ReplyError.class, () -> ChatAi.messageContent(response));
    }
  }
}
