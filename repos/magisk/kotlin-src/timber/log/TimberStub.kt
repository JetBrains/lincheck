// STUB, not upstream: the API of com.jakewharton.timber:timber 5.0.1 that RootUtils uses; logging does nothing.
package timber.log

class Timber private constructor() {
    abstract class Tree {
        protected open fun log(priority: Int, tag: String?, message: String, t: Throwable?) {}
    }

    open class DebugTree : Tree() {
        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {}
    }

    companion object Forest {
        @JvmStatic fun d(message: String?, vararg args: Any?) {}
        @JvmStatic fun e(t: Throwable?) {}
        @JvmStatic fun plant(tree: Tree) {}
    }
}
