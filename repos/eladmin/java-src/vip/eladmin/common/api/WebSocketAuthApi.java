package vip.eladmin.common.api;

import lombok.Value;

/**
 * WebSocket 握手凭据与在线会话校验，供公共推送模块调用。
 */
public interface WebSocketAuthApi {

    String issueTicket(String token, String channel);

    Connection consumeTicket(String ticket, String channel);

    boolean isSessionActive(String sessionId);

    @Value
    final class Connection { /* delombok (hunt): */ public Connection(String sessionId, Long userId) { this.sessionId = sessionId; this.userId = userId; } public String getSessionId() { return sessionId; } public Long getUserId() { return userId; }
        private final String sessionId;
        private final Long userId;
    }
}
