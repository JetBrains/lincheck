// Elasticsearch 9.5.6 — org.elasticsearch.index.engine.LiveVersionMap: the two flags of its "safe access"
// protocol, `VersionLookup.unsafe` and `Maps.needsSafeAccess`, are deliberately plain fields
// ("these values can both be non-volatile since it's ok to read a stale value per doc ID", LiveVersionMap.java:57).
//
// The class has no thread-safe API of its own: its contract is the protocol InternalEngine follows around it.
// This test therefore drives the real LiveVersionMap (and its KeyedLock) with the engine's call sequences,
// copied from InternalEngine.java, and replaces Lucene by the minimum the protocol depends on (LuceneModel).
// What is checked: an operation that finds, under the per-uid lock, that a document was handed to the IndexWriter
// also finds that document — in the version map or in the current reader.
//
// Status: the logs in out/logs were produced by the previous result encoding of upsert()/lookup()
// (2 * added + found, kept in out/as-run/). That encoding was wrong for lookup(): it reads "added" under the
// uid lock and the reader after releasing it, so "found although not added" (1) is a legal outcome when another
// thread indexes and refreshes in between, yet no sequential run produces it — the classic checker reported
// exactly that for the three-thread case. The encoding below reports the violation only; it has not been run.
package org.elasticsearch.index.engine

import hunt.Case
import hunt.EsBootstrap
import hunt.Hunt
import org.apache.lucene.util.BytesRef
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.Model
import org.junit.Test
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.locks.ReentrantLock

/**
 * Lucene as far as the protocol is concerned: the uids the IndexWriter has received, the uids the current
 * internal reader shows, and a refresh that publishes the former while notifying the version map in the order
 * of `ReferenceManager.doMaybeRefresh` (refreshLock; beforeRefresh; reopen and swap; afterRefresh).
 * All of its own state is atomic, so every weak behaviour comes from LiveVersionMap.
 */
class LuceneModel(private val versionMap: LiveVersionMap) {
    private val added = AtomicIntegerArray(3)
    private val visible = AtomicIntegerArray(3)
    private val refreshLock = ReentrantLock()

    fun addDocument(key: Int) {
        added.set(key, 1)
    }

    fun isAdded(key: Int): Boolean = added.get(key) == 1

    fun isVisible(key: Int): Boolean = visible.get(key) == 1

    fun refresh() {
        refreshLock.lock()
        try {
            versionMap.beforeRefresh()
            var key = 0
            while (key < 3) {
                if (added.get(key) == 1) visible.set(key, 1)
                key++
            }
            versionMap.afterRefresh(true)
        } finally {
            refreshLock.unlock()
        }
    }
}

class LiveVersionMapProtocolTest {
    private val versionMap = LiveVersionMap()
    private val lucene = LuceneModel(versionMap)
    private val uids: Array<BytesRef> = arrayOf(BytesRef(byteArrayOf(0)), BytesRef(byteArrayOf(1)), BytesRef(byteArrayOf(2)))

    /**
     * `InternalEngine.index` for an append-only operation (auto-generated id, not a retry; InternalEngine.java:1238-1347):
     * no version lookup, the document goes to Lucene, then `maybePutIndexUnderLock` records it or marks the map unsafe.
     */
    @Operation
    fun index(key: Int) {
        val uid = uids[key]
        val lock = versionMap.acquireLock(uid)
        try {
            lucene.addDocument(key)
            versionMap.maybePutIndexUnderLock(uid, IndexVersionValue(null, 1L, 1L, 1L))
        } finally {
            lock.close()
        }
    }

    /**
     * `InternalEngine.index` for an operation that needs the current version of its document
     * (`planIndexingAsPrimary`, InternalEngine.java:1776-1788, and `resolveDocVersion`, 1096-1125).
     *
     * @return 1 if the lookup found the document, 2 if it did not although the IndexWriter had already received
     *         this uid (the violation), 0 if the uid is new.
     */
    @Operation
    fun upsert(key: Int): Int {
        val uid = uids[key]
        var code = 0
        val lock = versionMap.acquireLock(uid)
        try {
            versionMap.enforceSafeAccess()
            val versionValue = getVersionFromMap(uid)
            val found = versionValue != null || lucene.isVisible(key)
            val added = lucene.isAdded(key)
            code = if (found) 1 else if (added) 2 else 0
            lucene.addDocument(key)
            versionMap.maybePutIndexUnderLock(uid, IndexVersionValue(null, 1L, 1L, 1L))
        } finally {
            lock.close()
        }
        return code
    }

    /**
     * `InternalEngine.realtimeGetUnderLock` (InternalEngine.java:946-1022): the version map under the uid lock,
     * the current internal reader after releasing it.
     *
     * @return 1 if the lookup found the document, 2 if it did not although the IndexWriter had already received
     *         this uid when the uid lock was held (the violation), 0 otherwise.
     */
    @Operation
    fun lookup(key: Int): Int {
        val uid = uids[key]
        var versionValue: VersionValue? = null
        var added = false
        val lock = versionMap.acquireLock(uid)
        try {
            versionValue = getVersionFromMap(uid)
            added = lucene.isAdded(key)
        } finally {
            lock.close()
        }
        val found = versionValue != null || lucene.isVisible(key)
        return if (found) 1 else if (added) 2 else 0
    }

    /** A refresh of the internal reader, as issued by the scheduled refresh or any other caller. */
    @Operation
    fun refresh() {
        lucene.refresh()
    }

    /** `InternalEngine.getVersionFromMap` (InternalEngine.java:1127-1149). */
    private fun getVersionFromMap(uid: BytesRef): VersionValue? {
        if (versionMap.isUnsafe()) {
            synchronized(versionMap) {
                if (versionMap.isUnsafe()) {
                    lucene.refresh()
                }
                versionMap.enforceSafeAccess()
            }
        }
        return versionMap.getUnderLock(uid)
    }

    private fun base(): LincheckSettings = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = Hunt.cap(1000)
        }
    }

    private fun cases(): List<Case> = listOf(
        // The reader of the unsafe flag is ordered after its writer only by the uid lock.
        Case("index-vs-lookup") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread { actor(LiveVersionMapProtocolTest::index, 1) }
                            thread { actor(LiveVersionMapProtocolTest::lookup, 1) }
                        }
                        post {
                            actor(LiveVersionMapProtocolTest::lookup, 1)
                        }
                    }
                }
            }
        },
        // The same with a reader that also switches the map to safe access and indexes the uid itself.
        Case("index-vs-upsert") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread { actor(LiveVersionMapProtocolTest::index, 1) }
                            thread { actor(LiveVersionMapProtocolTest::upsert, 1) }
                        }
                        post {
                            actor(LiveVersionMapProtocolTest::lookup, 1)
                        }
                    }
                }
            }
        },
        // The refresh reads needsSafeAccess and unsafe of the maps it replaces without any lock.
        Case("upsert-twice-vs-refresh") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread {
                                actor(LiveVersionMapProtocolTest::upsert, 1)
                                actor(LiveVersionMapProtocolTest::upsert, 1)
                            }
                            thread { actor(LiveVersionMapProtocolTest::refresh) }
                        }
                        post {
                            actor(LiveVersionMapProtocolTest::lookup, 1)
                        }
                    }
                }
            }
        },
        // enforceSafeAccess() on behalf of another uid races with maybePutIndexUnderLock's read of the flag.
        Case("index-vs-other-uid") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread {
                                actor(LiveVersionMapProtocolTest::index, 1)
                                actor(LiveVersionMapProtocolTest::lookup, 1)
                            }
                            thread {
                                actor(LiveVersionMapProtocolTest::upsert, 2)
                                actor(LiveVersionMapProtocolTest::lookup, 1)
                            }
                        }
                        post {
                            actor(LiveVersionMapProtocolTest::lookup, 1)
                            actor(LiveVersionMapProtocolTest::lookup, 2)
                        }
                    }
                }
            }
        },
        // Three threads: the unsafe mark, the lookup and a refresh that swaps the maps in between.
        Case("index-vs-lookup-vs-refresh") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread { actor(LiveVersionMapProtocolTest::index, 1) }
                            thread { actor(LiveVersionMapProtocolTest::lookup, 1) }
                            thread { actor(LiveVersionMapProtocolTest::refresh) }
                        }
                        post {
                            actor(LiveVersionMapProtocolTest::lookup, 1)
                        }
                    }
                }
            }
        },
    )

    @Test fun classic() = Hunt.run(LiveVersionMapProtocolTest::class.java, null, cases())
    @Test fun sc() = Hunt.run(LiveVersionMapProtocolTest::class.java, Model.SC, cases())
    @Test fun jmm() = Hunt.run(LiveVersionMapProtocolTest::class.java, Model.JMM, cases())

    companion object {
        init {
            // Class initializers must not run for the first time inside a checked execution.
            EsBootstrap.ensure()
            val warmUp = LiveVersionMapProtocolTest()
            warmUp.index(1)
            warmUp.lookup(1)
            warmUp.upsert(2)
            warmUp.upsert(2)
            warmUp.refresh()
            warmUp.lookup(2)
            warmUp.lookup(0)
        }
    }
}
