// Probes which JVM concurrency APIs the event-structure strategy models faithfully.
// Every case is sequentially deterministic: one thread performs writes through some API and reads them back
// (or a helper thread does, fully joined before the read), so the only correct outcome is known in advance.
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Assert.*
import org.junit.Test
import java.lang.invoke.MethodHandles
import java.lang.invoke.VarHandle
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import java.util.concurrent.locks.*
import kotlin.concurrent.thread

class Cell { @JvmField var plain = 0; @JvmField @Volatile var vol = 0; @JvmField var ref: Any? = null; @JvmField var lng = 0L }

object Handles {
    val PLAIN: VarHandle = MethodHandles.lookup().findVarHandle(Cell::class.java, "plain", Int::class.javaPrimitiveType)
    val REF: VarHandle = MethodHandles.lookup().findVarHandle(Cell::class.java, "ref", Any::class.java)
    val INT_ARRAY: VarHandle = MethodHandles.arrayElementVarHandle(IntArray::class.java)
    val AFU: AtomicIntegerFieldUpdater<Cell> = AtomicIntegerFieldUpdater.newUpdater(Cell::class.java, "vol")
    val UNSAFE: sun.misc.Unsafe = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").let { it.isAccessible = true; it.get(null) as sun.misc.Unsafe }
    val PLAIN_OFFSET: Long = UNSAFE.objectFieldOffset(Cell::class.java.getDeclaredField("plain"))
    val LNG_OFFSET: Long = UNSAFE.objectFieldOffset(Cell::class.java.getDeclaredField("lng"))
    val REF_OFFSET: Long = UNSAFE.objectFieldOffset(Cell::class.java.getDeclaredField("ref"))
    val ARRAY_BASE: Long = UNSAFE.arrayBaseOffset(Array<Any?>::class.java).toLong()
    val ARRAY_SCALE: Long = UNSAFE.arrayIndexScale(Array<Any?>::class.java).toLong()
    val LONG_ARRAY_BASE: Long = UNSAFE.arrayBaseOffset(LongArray::class.java).toLong()
}

class ApiCoverageTest {
    private fun <T> expect(expected: T, block: () -> T) {
        for (model in Model.values()) {
            val e = explore(model, invocations = 2000, block = block)
            assertNull("$model: ${e.failure}", e.failure)
            assertTrue("$model: exceptions ${e.exceptions}", e.exceptions.isEmpty())
            assertEquals("$model outcomes", setOf(expected), e.distinctValues)
        }
    }

    /** Reads, runs [writer] in a helper thread that is joined, and reads again: the outcome is deterministic. */
    private fun <T> afterThread(writer: () -> Unit, reader: () -> T): T {
        // Read first: the checker captures a location's initial value lazily at its first access,
        // which would hide a write it does not model.
        runCatching { reader() }
        val t = thread { writer() }
        t.join()
        return reader()
    }

    @Test fun plainField() = expect(1) { val c = Cell(); afterThread({ c.plain = 1 }) { c.plain } }
    @Test fun volatileField() = expect(1) { val c = Cell(); afterThread({ c.vol = 1 }) { c.vol } }
    @Test fun atomicInteger() = expect(3) { val a = AtomicInteger(); afterThread({ a.set(1); a.incrementAndGet(); a.lazySet(a.get() + 1) }) { a.get() } }
    @Test fun atomicIntegerUpdateAndGet() = expect(7) { val a = AtomicInteger(); afterThread({ a.updateAndGet { it + 3 }; a.accumulateAndGet(4) { x, y -> x + y } }) { a.get() } }
    @Test fun atomicLongLazySet() = expect(5L) { val a = AtomicLong(); afterThread({ a.lazySet(5) }) { a.get() } }
    @Test fun atomicReference() = expect("b") { val a = AtomicReference("a"); afterThread({ a.compareAndSet("a", "b") }) { a.get() } }
    @Test fun atomicReferenceLazySetPlainGet() = expect("b") { val a = AtomicReference("a"); afterThread({ a.lazySet("b") }) { a.getPlain() } }
    @Test fun atomicIntegerArray() = expect(4) { val a = AtomicIntegerArray(2); afterThread({ a.set(0, 1); a.lazySet(1, 3) }) { a.get(0) + a.get(1) } }
    @Test fun atomicReferenceArray() = expect("xy") { val a = AtomicReferenceArray<String>(2); afterThread({ a.lazySet(0, "x"); a.compareAndSet(1, null, "y") }) { a.get(0) + a.get(1) } }
    @Test fun atomicFieldUpdater() = expect(3) { val c = Cell(); afterThread({ Handles.AFU.lazySet(c, 1); Handles.AFU.addAndGet(c, 2) }) { Handles.AFU.get(c) } }
    @Test fun atomicMarkableReference() = expect(true) { val a = AtomicMarkableReference("a", false); afterThread({ a.compareAndSet("a", "b", false, true) }) { a.isMarked && a.reference == "b" } }
    @Test fun atomicStampedReference() = expect(7) { val a = AtomicStampedReference("a", 0); afterThread({ a.set("b", 7) }) { a.stamp } }
    @Test fun longAdder() = expect(3L) { val a = LongAdder(); afterThread({ a.add(1); a.add(2) }) { a.sum() } }
    @Test fun varHandleModes() = expect(4) { val c = Cell(); afterThread({ Handles.PLAIN.set(c, 1); Handles.PLAIN.setOpaque(c, 2); Handles.PLAIN.setRelease(c, 3); Handles.PLAIN.setVolatile(c, 4) }) { Handles.PLAIN.getAcquire(c) as Int } }
    @Test fun varHandleCasAndAdd() = expect(6) { val c = Cell(); afterThread({ Handles.PLAIN.compareAndSet(c, 0, 5); Handles.PLAIN.getAndAdd(c, 1) }) { Handles.PLAIN.getVolatile(c) as Int } }
    @Test fun varHandleBitwise() = expect(6) { val c = Cell(); afterThread({ Handles.PLAIN.getAndBitwiseOr(c, 6) }) { Handles.PLAIN.getVolatile(c) as Int } }
    @Test fun varHandleArray() = expect(9) { val a = IntArray(2); afterThread({ Handles.INT_ARRAY.setRelease(a, 1, 9) }) { Handles.INT_ARRAY.getAcquire(a, 1) as Int } }
    @Test fun varHandleCompareAndExchange() = expect("b") { val c = Cell(); afterThread({ Handles.REF.compareAndExchange(c, null, "a"); Handles.REF.weakCompareAndSetPlain(c, "a", "b") }) { Handles.REF.get(c) as String? ?: "null" } }
    @Test fun unsafePutOrdered() = expect(5) { val c = Cell(); afterThread({ Handles.UNSAFE.putOrderedInt(c, Handles.PLAIN_OFFSET, 5) }) { Handles.UNSAFE.getIntVolatile(c, Handles.PLAIN_OFFSET) } }
    @Test fun unsafePlainAndVolatile() = expect(7L) { val c = Cell(); afterThread({ Handles.UNSAFE.putLong(c, Handles.LNG_OFFSET, 3); Handles.UNSAFE.putLongVolatile(c, Handles.LNG_OFFSET, Handles.UNSAFE.getLong(c, Handles.LNG_OFFSET) + 4) }) { c.lng } }
    @Test fun unsafeCasAndAdd() = expect(6L) { val c = Cell(); afterThread({ Handles.UNSAFE.compareAndSwapLong(c, Handles.LNG_OFFSET, 0, 5); Handles.UNSAFE.getAndAddLong(c, Handles.LNG_OFFSET, 1) }) { c.lng } }
    @Test fun unsafeGetAndSetObject() = expect("b") { val c = Cell(); afterThread({ Handles.UNSAFE.getAndSetObject(c, Handles.REF_OFFSET, "a"); Handles.UNSAFE.putOrderedObject(c, Handles.REF_OFFSET, "b") }) { c.ref as String } }
    @Test fun unsafeObjectArray() = expect("xy") { val a = arrayOfNulls<Any>(2); afterThread({ Handles.UNSAFE.putOrderedObject(a, Handles.ARRAY_BASE, "x"); Handles.UNSAFE.putObject(a, Handles.ARRAY_BASE + Handles.ARRAY_SCALE, "y") }) { "" + a[0] + Handles.UNSAFE.getObjectVolatile(a, Handles.ARRAY_BASE + Handles.ARRAY_SCALE) } }
    @Test fun unsafeLongArray() = expect(11L) { val a = LongArray(2); afterThread({ Handles.UNSAFE.putOrderedLong(a, Handles.LONG_ARRAY_BASE + 8, 11) }) { Handles.UNSAFE.getLongVolatile(a, Handles.LONG_ARRAY_BASE + 8) } }
    @Test fun unsafeBitwise() = expect(2) { val c = Cell(); afterThread({ Handles.UNSAFE.putInt(c, Handles.PLAIN_OFFSET, 3); Handles.PLAIN.getAndBitwiseAnd(c, 2) }) { c.plain } }
    @Test fun atomicIntegerGetAndUpdate() = expect(5) { val a = AtomicInteger(); afterThread({ a.getAndUpdate { it + 5 } }) { a.get() } }
    @Test fun atomicLongAccumulate() = expect(5L) { val a = AtomicLong(); afterThread({ a.getAndAccumulate(5) { x, y -> x + y } }) { a.get() } }
    @Test fun atomicBoolean() = expect(true) { val a = AtomicBoolean(); afterThread({ a.compareAndSet(false, true) }) { a.get() } }
    @Test fun atomicReferenceGetAndUpdate() = expect("ab") { val a = AtomicReference("a"); afterThread({ a.getAndUpdate { it + "b" } }) { a.get() } }
    @Test fun atomicFieldUpdaterUpdate() = expect(4) { val c = Cell(); afterThread({ Handles.AFU.updateAndGet(c) { it + 4 } }) { Handles.AFU.get(c) } }
    @Test fun longAccumulator() = expect(7L) { val a = LongAccumulator(Long::plus, 0); afterThread({ a.accumulate(3); a.accumulate(4) }) { a.get() } }
    @Test fun concurrentSkipListMap() = expect(2) { val m = ConcurrentSkipListMap<Int, Int>(); afterThread({ m[1] = 1; m[2] = 2 }) { m.size } }
    @Test fun concurrentLinkedDeque() = expect(2) { val q = ConcurrentLinkedDeque<Int>(); afterThread({ q.addFirst(1); q.addLast(2) }) { q.size } }
    @Test fun stampedLockOptimisticRead() = expect(1) { val c = Cell(); val l = StampedLock(); afterThread({ val s = l.writeLock(); try { c.plain = 1 } finally { l.unlockWrite(s) } }) { var s = l.tryOptimisticRead(); var v = c.plain; if (!l.validate(s)) { s = l.readLock(); try { v = c.plain } finally { l.unlockRead(s) } }; v } }
    @Test fun phaser() = expect(1) { val c = Cell(); val p = Phaser(1); val t = thread { c.plain = 1; p.arrive() }; p.awaitAdvance(0); val r = c.plain; t.join(); r }
    @Test fun exchangerFree() = expect(3) { val c = Cell(); afterThread({ c.plain = 1; c.vol = 2 }) { c.plain + c.vol } }
    @Test fun reflectionFieldSet() = expect(9) { val c = Cell(); val f = Cell::class.java.getDeclaredField("plain"); afterThread({ f.setInt(c, 9) }) { c.plain } }
    @Test fun arrayElements() = expect(3) { val a = IntArray(2); afterThread({ a[0] = 1; a[1] = 2 }) { a[0] + a[1] } }
    @Test fun arrayCopy() = expect(3) { val a = IntArray(2); val b = IntArray(2); afterThread({ a[0] = 1; a[1] = 2; System.arraycopy(a, 0, b, 0, 2) }) { b[0] + b[1] } }
    @Test fun arraysCopyOf() = expect(3) { val a = IntArray(2); val h = arrayOfNulls<IntArray>(1); afterThread({ a[0] = 1; a[1] = 2; h[0] = a.copyOf(4) }) { h[0]!![0] + h[0]!![1] } }
    @Test fun arrayClone() = expect(3) { val a = IntArray(2); val h = arrayOfNulls<IntArray>(1); afterThread({ a[0] = 1; a[1] = 2; h[0] = a.clone() }) { h[0]!![0] + h[0]!![1] } }
    @Test fun arraysFill() = expect(14) { val a = IntArray(2); afterThread({ java.util.Arrays.fill(a, 7) }) { a[0] + a[1] } }
    @Test fun synchronizedBlock() = expect(2) { val c = Cell(); val t = thread { synchronized(c) { c.plain++ } }; synchronized(c) { c.plain++ }; t.join(); c.plain }
    @Test fun reentrantLock() = expect(2) { val c = Cell(); val l = ReentrantLock(); val t = thread { l.lock(); try { c.plain++ } finally { l.unlock() } }; l.lock(); try { c.plain++ } finally { l.unlock() }; t.join(); c.plain }
    @Test fun readWriteLock() = expect(2) { val c = Cell(); val l = ReentrantReadWriteLock(); val t = thread { l.writeLock().lock(); try { c.plain++ } finally { l.writeLock().unlock() } }; l.writeLock().lock(); try { c.plain++ } finally { l.writeLock().unlock() }; t.join(); l.readLock().lock(); try { c.plain } finally { l.readLock().unlock() } }
    @Test fun stampedLockWrite() = expect(2) { val c = Cell(); val l = StampedLock(); val t = thread { val s = l.writeLock(); try { c.plain++ } finally { l.unlockWrite(s) } }; val s = l.writeLock(); try { c.plain++ } finally { l.unlockWrite(s) }; t.join(); c.plain }
    @Test fun semaphore() = expect(2) { val c = Cell(); val s = Semaphore(1); val t = thread { s.acquire(); try { c.plain++ } finally { s.release() } }; s.acquire(); try { c.plain++ } finally { s.release() }; t.join(); c.plain }
    @Test fun countDownLatch() = expect(1) { val c = Cell(); val l = CountDownLatch(1); val t = thread { c.plain = 1; l.countDown() }; l.await(); val r = c.plain; t.join(); r }
    @Test fun waitNotify() = expect(1) { val c = Cell(); val t = thread { synchronized(c) { c.plain = 1; (c as Object).notifyAll() } }; synchronized(c) { while (c.plain == 0) (c as Object).wait() }; t.join(); c.plain }
    @Test fun condition() = expect(1) { val c = Cell(); val l = ReentrantLock(); val cond = l.newCondition(); val t = thread { l.lock(); try { c.plain = 1; cond.signalAll() } finally { l.unlock() } }; l.lock(); try { while (c.plain == 0) cond.await() } finally { l.unlock() }; t.join(); c.plain }
    @Test fun parkUnpark() = expect(1) { val c = Cell(); val main = Thread.currentThread(); val t = thread { c.vol = 1; LockSupport.unpark(main) }; while (c.vol == 0) LockSupport.park(); t.join(); c.vol }
    @Test fun concurrentHashMap() = expect(3) { val m = ConcurrentHashMap<Int, Int>(); afterThread({ m[1] = 1; m.merge(1, 2, Int::plus) }) { m[1]!! } }
    @Test fun concurrentLinkedQueue() = expect(1) { val q = ConcurrentLinkedQueue<Int>(); afterThread({ q.add(1); q.add(2) }) { q.poll()!! } }
    @Test fun copyOnWriteArrayList() = expect(2) { val l = CopyOnWriteArrayList<Int>(); afterThread({ l.add(1); l.add(2) }) { l.size } }
    @Test fun linkedBlockingQueue() = expect(1) { val q = LinkedBlockingQueue<Int>(); val t = thread { q.put(1) }; val r = q.take(); t.join(); r }
    @Test fun arrayBlockingQueue() = expect(1) { val q = ArrayBlockingQueue<Int>(1); val t = thread { q.put(1) }; val r = q.take(); t.join(); r }
    @Test fun completableFuture() = expect(1) { val f = CompletableFuture<Int>(); val t = thread { f.complete(1) }; val r = f.get(); t.join(); r }
    @Test fun threadLocal() = expect(1) { val tl = ThreadLocal.withInitial { 0 }; val c = Cell(); afterThread({ tl.set(5); c.plain = 1 }) { tl.get() + c.plain } }
    @Test fun hashMapUnderLock() = expect(2) { val m = HashMap<Int, Int>(); val t = thread { synchronized(m) { m[1] = 1 } }; synchronized(m) { m[2] = 2 }; t.join(); m.size }
    @Test fun stringBuilder() = expect("ab") { val sb = StringBuilder(); afterThread({ sb.append("a").append("b") }) { sb.toString() } }
    @Test fun arrayList() = expect(2) { val l = ArrayList<Int>(); afterThread({ l.add(1); l.add(2) }) { l.size } }
    @Test fun finalFieldPublication() = expect(1) { val h = arrayOfNulls<java.util.Optional<Int>>(1); afterThread({ h[0] = java.util.Optional.of(1) }) { h[0]!!.get() } }
}
