package com.auratrade.intelligence;

import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/** Read-only handshake boundary; no subscription or event fan-out is enabled yet. */
final class RecommendationSocketHandler extends TextWebSocketHandler {
  @Override
  public void afterConnectionEstablished(WebSocketSession session) throws Exception {
    if (session.getPrincipal() == null) {
      session.close(CloseStatus.POLICY_VIOLATION);
      return;
    }
    session.sendMessage(new TextMessage("{\"type\":\"snapshot.required\",\"schemaVersion\":1}"));
    session.close(CloseStatus.NORMAL);
  }

  @Override
  protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
    session.close(CloseStatus.POLICY_VIOLATION);
  }
}
