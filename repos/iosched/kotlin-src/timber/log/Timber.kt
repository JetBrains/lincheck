// STUB (not upstream): the two logging calls of the copied files (Timber 5's `Timber.Forest`). No behaviour.
package timber.log

class Timber private constructor() {
    companion object Forest {
        @JvmStatic fun d(t: Throwable?) {}
        @JvmStatic fun e(message: String?, vararg args: Any?) {}
    }
}
