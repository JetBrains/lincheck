// Test-only copy of app.revanced.manager.data.redux.Store (Redux.kt @2a88257b, lines 18-65) with one change:
// the runner waits for the next action with select { onReceive; onTimeout(200) } instead of
// withTimeoutOrNull(200L) { queueChannel.receive() }. A select takes an element from the channel only if it selects
// that clause, so the timeout can no longer drop an element that receive() had already taken.
// Everything else is verbatim; Action and ActionContext are the app's.
import android.util.Log
import app.revanced.manager.data.redux.Action
import app.revanced.manager.data.redux.ActionContext
import app.revanced.manager.util.tag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class FixedStore<S>(private val coroutineScope: CoroutineScope, initialState: S) : ActionContext {
    private val _state = MutableStateFlow(initialState)
    val state = _state.asStateFlow()

    // Do not touch these without the lock.
    private var isRunningActions = false
    private val queueChannel = Channel<Action<S>>(capacity = 10)
    private val lock = Mutex()

    suspend fun dispatch(action: Action<S>) = lock.withLock {
        Log.d(tag, "Dispatching $action")
        queueChannel.send(action)

        if (isRunningActions) return@withLock
        isRunningActions = true
        coroutineScope.launch {
            runActions()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun runActions() {
        while (true) {
            val action = select<Action<S>?> {
                queueChannel.onReceive { it }
                onTimeout(200L) { null }
            }
            if (action == null) {
                Log.d(tag, "Stopping action runner")
                lock.withLock {
                    // New actions may be dispatched during the timeout.
                    isRunningActions = !queueChannel.isEmpty
                    if (!isRunningActions) return
                }
                continue
            }

            Log.d(tag, "Running $action")
            _state.value = try {
                with(action) { this@FixedStore.execute(_state.value) }
            } catch (c: CancellationException) {
                // This is done without the lock, but cancellation usually means the store is no longer needed.
                isRunningActions = false
                throw c
            } catch (e: Exception) {
                action.catch(e)
                continue
            }
        }
    }
}
