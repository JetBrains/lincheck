// Spotube @8fbb86ea — org.spotube.spotube.core.network.github.GitHubClient: the first requests after a start load
// the persisted rate-limit state through a double-checked flag (`ensureRateLimitsLoaded`, GitHubClient.kt:318-326).
// The flag `rateLimitsLoaded` (line 128) is a plain field, read without the lock at line 319 and set at line 324,
// after the merge into `_rateLimits` (line 323); `holdBackSeconds` reads `_rateLimits` at line 330.
// KDoc (lines 104-105): "After a 403/429 refusal nothing goes out for that bucket until it resets."
// Scenario: the store holds a "core" block that lasts past the test clock, and no cached answer. Two threads call
// get() for the same URL. Each must be held back (GitHubRateLimitedException); a thread that goes on to send the
// request has not seen the persisted block. The HttpClient is an empty instance (no constructor run): the first
// thing a request does with it (`monitor.raise`, HttpClient.kt:1423) throws a NullPointerException, so a request
// attempt shows as an outcome without running Ktor's pipeline. A constructed client made the checker traverse and
// instrument its whole object graph (Ktor plugins, kotlinx.coroutines' scheduler): out/logs/run1-no-progress/.
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.Model
import org.junit.Assert.assertNull
import org.junit.Test
import org.spotube.spotube.core.network.github.GitHubCacheStore
import org.spotube.spotube.core.network.github.GitHubClient
import org.spotube.spotube.core.network.github.GitHubRateLimitedException
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

private const val API_URL = "https://api.github.com/repos/o/r/releases"

/** The "core" bucket as GitHubCacheStore persists it (`PersistedRateLimit`): blocked until 2033-05-18. */
private const val BLOCKED_CORE = """{"core":{"blockedUntil":2000000000}}"""

class FixedClock(private val epochSeconds: Long) : Clock {
    override fun now(): Instant = Instant.fromEpochSeconds(epochSeconds)
}

/** An HttpClient whose constructor never ran: GitHubClient only stores it unless a thread misses the block. */
private fun emptyHttpClient(): HttpClient {
    val f = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
    return (f.get(null) as sun.misc.Unsafe).allocateInstance(HttpClient::class.java) as HttpClient
}

private fun outcomeOf(cell: AtomicReference<String>, client: GitHubClient): suspend () -> Unit = {
    val outcome = try {
        client.get(API_URL, 1.hours)
        "response"
    } catch (e: GitHubRateLimitedException) {
        "limited"
    } catch (e: Exception) {
        "request(${e.javaClass.simpleName})"
    }
    cell.set(outcome)
}

/** Two first requests race on the persisted rate-limit load; returns "A=<outcome> B=<outcome>". */
private fun firstRequests(http: HttpClient): String {
    val store = GitHubCacheStore(MemoryPreferencesStore(preferencesOf(stringPreferencesKey("rate_limits") to BLOCKED_CORE)))
    val client = GitHubClient(http, store, clock = FixedClock(1_800_000_000))
    val a = AtomicReference("suspended")
    val b = AtomicReference("suspended")
    val bodyA = outcomeOf(a, client)
    val bodyB = outcomeOf(b, client)
    val t1 = thread { startHere(bodyA) }
    val t2 = thread { startHere(bodyB) }
    t1.join(); t2.join()
    val result = "A=${a.get()} B=${b.get()}"
    check(result == "A=limited B=limited") { "forbidden outcome: $result" }
    return result
}

class GitHubClientRateLimitLoadTest {
    private fun warmUp(): HttpClient {
        printCoroutinesJar()
        Logger.setMinSeverity(Severity.Assert) // `fetch` logs a failed request (GitHubClient.kt:258)
        val http = emptyHttpClient()
        // Load the classes of both paths on real threads: the held-back one, and the request one.
        repeat(3) {
            val t = System.nanoTime()
            println("warm-up: ${firstRequests(http)} in ${(System.nanoTime() - t) / 1_000_000} ms")
        }
        val sent = AtomicReference("none")
        startHere { try { http.get(API_URL) } catch (e: NullPointerException) { sent.set("request(NullPointerException)") } }
        println("warm-up request path: ${sent.get()}")
        return http
    }

    @Test fun classic() {
        val http = warmUp()
        val n = classicWithin(budgetMillis = 95_000, invocations = 2_000) { firstRequests(http) }
        println("HUNT_CLASSIC firstRequests: $n programs explored (the rest skipped when the budget ran out)")
        check(n > 0) { "no program ran" }
    }

    @Test fun sc() {
        val http = warmUp()
        val e = explorePrimed("firstRequests", Model.SC, 4_096, HuntBudget(95_000)) { firstRequests(http) }
        assertNull(e.failure)
        check(e.values.isNotEmpty()) { "no execution completed" }
    }

    @Test fun jmm() {
        val http = warmUp()
        val e = explorePrimed("firstRequests", Model.JMM, 4_096, HuntBudget(95_000)) { firstRequests(http) }
        assertNull(e.failure)
        check(e.values.isNotEmpty()) { "no execution completed" }
    }
}
