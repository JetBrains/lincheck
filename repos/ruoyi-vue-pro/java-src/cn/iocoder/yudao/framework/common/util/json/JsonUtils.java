package cn.iocoder.yudao.framework.common.util.json;

/**
 * HUNT STUB of yudao-common's JsonUtils: only toJsonString, the one method SseEventEncoder calls.
 * It returns String.valueOf(object) instead of Jackson JSON: the tests only look for the close reason in the payload
 * of an SSE event, and keeping Jackson (and its serializer caches) out of the analysed executions keeps the
 * event-structure checker fast. The upstream class relies on Lombok's @SneakyThrows, which hunt-javac (-proc:none)
 * cannot process.
 */
public class JsonUtils {

    public static String toJsonString(Object object) {
        return String.valueOf(object);
    }

}
