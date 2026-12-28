// Test support, not a test: an SseEmitter whose output is recorded instead of written to an HTTP response.
// It lives in Spring MVC's package because ResponseBodyEmitter.Handler and ResponseBodyEmitter.initialize are
// package-private: Spring MVC's ResponseBodyEmitterReturnValueHandler initialises every emitter the same way,
// with a handler that writes to the servlet response.
package org.springframework.web.servlet.mvc.method.annotation

import org.springframework.http.MediaType
import java.util.function.Consumer

/** Records what the emitter writes, in order: each data chunk as text, `<complete>` and `<error>` for the end. */
class RecordingHandler(private val log: MutableList<String>) : ResponseBodyEmitter.Handler {
    override fun send(data: Any, mediaType: MediaType?) { log.add(data.toString()) }
    override fun complete() { log.add("<complete>") }
    override fun completeWithError(failure: Throwable) { log.add("<error>") }
    override fun onTimeout(callback: Runnable) {}
    override fun onError(callback: Consumer<Throwable>) {}
    override fun onCompletion(callback: Runnable) {}
}

/**
 * A new SseEmitter connected to a recording handler. The handler is called inside the emitter's monitor
 * (`ResponseBodyEmitter.send` and `complete` are synchronized), so [log] is in emission order.
 */
fun recordingEmitter(log: MutableList<String>): SseEmitter {
    val emitter = SseEmitter(0L)
    emitter.initialize(RecordingHandler(log))
    return emitter
}

/**
 * Summary of a recorded SSE stream: one token per event (its name, plus the close reason of a close event in
 * parentheses) and `complete`/`error` for the end. Example: `close(REPLACED) complete`. Plain string operations only.
 */
fun summarize(log: List<String>): String {
    val sb = StringBuilder()
    for (i in 0 until log.size) {
        val chunk = log[i]
        if (chunk.startsWith("event:")) {
            if (sb.length > 0) sb.append(' ')
            val end = chunk.indexOf('\n')
            sb.append(chunk, 6, if (end < 0) chunk.length else end)
        } else if (chunk.indexOf("reason=") >= 0) {
            val start = chunk.indexOf("reason=") + 7
            var end = chunk.indexOf(',', start)
            if (end < 0) end = chunk.length
            sb.append('(').append(chunk, start, end).append(')')
        } else if (chunk == "<complete>" || chunk == "<error>") {
            if (sb.length > 0) sb.append(' ')
            sb.append(chunk, 1, chunk.length - 1)
        }
    }
    return sb.toString()
}
