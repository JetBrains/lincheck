// Recording stand-ins for the two sides of a Reactive Streams link, shared by the ServiceTalk tests.
// They sit in ServiceTalk's package so that the tests can reach package-private classes.
package io.servicetalk.concurrent.api

import io.servicetalk.concurrent.PublisherSource
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * An upstream `Subscription` that records the demand and the cancellations it receives.
 * It flags calls that overlap (Reactive Streams rule 2.7: the methods of a `Subscription` are called serially)
 * and `request(n)` calls with `n <= 0` (the tests only ever request valid amounts).
 */
class RecordingSubscription(val id: Int) : PublisherSource.Subscription {
    val requested = AtomicLong()
    val cancels = AtomicInteger()
    private val overlaps = AtomicInteger()
    private val invalid = AtomicInteger()
    private val inCall = AtomicBoolean()

    /** Items this source has emitted; touched only by the thread that plays the source's subscriber. */
    var emitted = 0L

    override fun request(n: Long) {
        enter()
        if (n <= 0) invalid.incrementAndGet() else requested.addAndGet(n)
        inCall.set(false)
    }

    override fun cancel() {
        enter()
        cancels.incrementAndGet()
        inCall.set(false)
    }

    private fun enter() {
        if (inCall.getAndSet(true)) overlaps.incrementAndGet()
    }

    fun problems(): List<String> = buildList {
        if (overlaps.get() != 0) add("S$id: overlapping calls")
        if (invalid.get() != 0) add("S$id: invalid request(n)")
    }

    override fun toString() = "S$id(requested=${requested.get()}, emitted=$emitted, cancels=${cancels.get()})"
}

/**
 * A downstream `Subscriber` that records the items and the terminal signal it receives.
 * It flags overlapping signals (rule 1.3: signals are delivered serially), items after the terminal signal and a
 * second terminal signal. Its plain fields rely on the serialization the publisher must provide.
 */
class RecordingSubscriber : PublisherSource.Subscriber<Int> {
    var subscription: PublisherSource.Subscription? = null
    val items = ArrayList<Int>()
    var terminal: String? = null
    val problems = ArrayList<String>()
    private val inCall = AtomicBoolean()

    override fun onSubscribe(subscription: PublisherSource.Subscription) {
        this.subscription = subscription
    }

    override fun onNext(t: Int?) {
        enter()
        if (terminal != null) problems.add("onNext($t) after $terminal")
        items.add(t ?: -1)
        inCall.set(false)
    }

    override fun onError(t: Throwable) = terminate("error")

    override fun onComplete() = terminate("complete")

    private fun terminate(kind: String) {
        enter()
        if (terminal != null) problems.add("$kind after $terminal")
        terminal = kind
        inCall.set(false)
    }

    private fun enter() {
        if (inCall.getAndSet(true)) problems.add("overlapping signals")
    }

    override fun toString() = "items=$items terminal=$terminal"
}

/** Formats the verdict of a post-part check: "ok", or the problems followed by the observed state. */
fun verdict(problems: List<String>, state: () -> String): String =
    if (problems.isEmpty()) "ok" else problems.joinToString("; ") + " | " + state()
