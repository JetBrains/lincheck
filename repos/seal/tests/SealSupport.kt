// Seal @5a4f5fb9 — shared helpers of the DownloaderV2Impl tests.
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.Snapshot
import com.junkfood.seal.download.DownloaderV2Impl
import com.junkfood.seal.download.Task
import com.junkfood.seal.util.DownloadUtil
import com.junkfood.seal.util.VideoInfo
import kotlinx.coroutines.Job

object SealSupport {
    private val UNSAFE: sun.misc.Unsafe =
        sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
            as sun.misc.Unsafe

    private val TASK_STATE_MAP_OFFSET =
        UNSAFE.objectFieldOffset(DownloaderV2Impl::class.java.getDeclaredField("taskStateMap"))

    /**
     * The progress callback that `Task.download()` hands to yt-dlp (DownloaderV2.kt:293-309): with
     * `-Xlambdas=class` the lambda is this class, and its constructor takes the captured downloader and task.
     */
    private val DOWNLOAD_PROGRESS_CALLBACK =
        Class.forName("com.junkfood.seal.download.DownloaderV2Impl\$download\$1\$1")
            .getDeclaredConstructor(DownloaderV2Impl::class.java, Task::class.java)
            .apply { isAccessible = true }

    /** One task, built once: `Task` reads the wall clock (`timeCreated`) when it is constructed. */
    val TASK = Task(url = "https://www.youtube.com/watch?v=seal", preferences = DownloadUtil.DownloadPreferences.EMPTY)

    private val INFO = VideoInfo(id = "seal", title = "Seal", originalUrl = TASK.url)

    /**
     * A DownloaderV2Impl whose constructor did not run, with an empty `taskStateMap`.
     *
     * The constructor's init block (DownloaderV2.kt:101-122) launches the scheduler and the backup collectors on
     * `Dispatchers.Default`/`Dispatchers.IO`, real thread pools that no checker can control. Both collectors only read
     * the map, except that the scheduler starts Idle/ReadyWithInfo tasks (doYourWork, lines 219-236); the tests use
     * a task that is already Running, so leaving them out removes no write to that task.
     */
    fun newDownloader(): DownloaderV2Impl {
        // In the app, Compose's GlobalSnapshotManager sends apply notifications continuously; doing it here keeps
        // the global snapshot's set of modified states from growing across invocations.
        Snapshot.sendApplyNotifications()
        val downloader = UNSAFE.allocateInstance(DownloaderV2Impl::class.java) as DownloaderV2Impl
        UNSAFE.putObject(downloader, TASK_STATE_MAP_OFFSET, mutableStateMapOf<Task, Task.State>())
        return downloader
    }

    /** The state that `download()` leaves behind once it has launched the download (line 349). */
    fun runningState(): Task.State =
        Task.State(
            downloadState = Task.DownloadState.Running(job = Job(), taskId = TASK.id),
            videoInfo = INFO,
            viewState = Task.ViewState(url = TASK.url, title = INFO.title),
        )

    @Suppress("UNCHECKED_CAST")
    fun progressCallback(downloader: DownloaderV2Impl, task: Task): (Float, Long, String) -> Unit =
        DOWNLOAD_PROGRESS_CALLBACK.newInstance(downloader, task) as (Float, Long, String) -> Unit

    fun describe(state: Task.DownloadState?): String =
        when (state) {
            null -> "absent"
            is Task.DownloadState.Running -> "Running(progress=${state.progress})"
            is Task.DownloadState.FetchingInfo -> "FetchingInfo"
            is Task.DownloadState.Canceled -> "Canceled(${state.action}, progress=${state.progress})"
            is Task.DownloadState.Error -> "Error(${state.action})"
            else -> state.toString()
        }
}
