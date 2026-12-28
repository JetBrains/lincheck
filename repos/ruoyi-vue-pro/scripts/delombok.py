# Hand-delombok of the copied upstream files (hunt-javac compiles with -proc:none).
# Appends, on one existing line of each file, the members Lombok would generate, so that every line number of the
# upstream file stays unchanged. Run once on fresh copies: python3 -I scripts/delombok.py java-src
import sys, os

ROOT = os.path.join(sys.argv[1], "cn/iocoder/yudao/framework")

def getter(t, n, boolean=False):
    cap = n[0].upper() + n[1:]
    return f"public {t} {'is' if boolean else 'get'}{cap}() {{ return this.{n}; }} "

def setter(t, n):
    cap = n[0].upper() + n[1:]
    return f"public void set{cap}({t} {n}) {{ this.{n} = {n}; }} "

def log(cls):
    return f" private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger({cls}.class);"

EDITS = {
    # @Data: getters and setters of every field (equals/hashCode/toString are not used by the tested code)
    "security/core/LoginUser.java": (74, "    " + "".join(
        getter(t, n) + setter(t, n) for t, n in [
            ("Long", "id"), ("Integer", "userType"), ("Map<String, String>", "info"), ("Long", "tenantId"),
            ("List<String>", "scopes"), ("LocalDateTime", "expiresTime"), ("Map<String, Object>", "context"),
            ("Long", "visitTenantId")])),
    # @AllArgsConstructor + @Getter on enums
    "common/enums/UserTypeEnum.java": (30, "    UserTypeEnum(Integer value, String name) { this.value = value; this.name = name; } "
                                           + getter("Integer", "value") + getter("String", "name")),
    "common/enums/DocumentEnum.java": (20, "    DocumentEnum(String url, String memo) { this.url = url; this.memo = memo; } "
                                           + getter("String", "url") + getter("String", "memo")),
    "sse/core/session/SseCloseReasonEnum.java": (28, "    SseCloseReasonEnum(boolean reconnect, String description) { this.reconnect = reconnect; this.description = description; } "
                                                 + getter("boolean", "reconnect", True) + getter("String", "description")),
    # @Slf4j
    "sse/core/session/SseEmitterSessionManager.java": (28, log("SseEmitterSessionManager")),
    # @Data
    "sse/core/message/SseMessage.java": (49, "    " + "".join(
        getter(t, n) + setter(t, n) for t, n in [
            ("String", "connectionId"), ("Integer", "userType"), ("Long", "userId"), ("String", "messageType"),
            ("String", "messageContent"), ("String", "eventId"), ("Long", "tenantId"), ("Long", "timestamp")])),
}
# SseConnection: @Slf4j on the class line, @Getter (fields not marked AccessLevel.NONE) on the blank line before '}'
SSE_CONNECTION = [(24, log("SseConnection")), (231, "    " + "".join(getter(t, n) for t, n in [
    ("String", "connectionId"), ("SseEmitter", "emitter"), ("Long", "tenantId"), ("Integer", "userType"),
    ("Long", "userId"), ("String", "clientId"), ("LocalDateTime", "expiresTime"), ("long", "createTime"),
    ("long", "lastActiveTime")]))]

def apply(path, edits):
    full = os.path.join(ROOT, path)
    with open(full, encoding="utf-8") as f:
        lines = f.read().split("\n")
    for n, text in edits:
        lines[n - 1] = lines[n - 1].rstrip("\n") + text
    with open(full, "w", encoding="utf-8") as f:
        f.write("\n".join(lines))

for path, (n, text) in EDITS.items():
    apply(path, [(n, text)])
apply("sse/core/session/SseConnection.java", SSE_CONNECTION)
print("ok")
