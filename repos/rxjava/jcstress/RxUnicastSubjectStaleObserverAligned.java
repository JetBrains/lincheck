package hunt;

import io.reactivex.rxjava3.core.Observer;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.subjects.UnicastSubject;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.ZZ_Result;

/**
 * Same race as RxUnicastSubjectStaleObserver, with the two threads aligned on purpose:
 * the observer hands the Disposable over in onSubscribe and waits (bounded) for the disposer's "go";
 * the disposer says "go", waits a pseudo-random 0..63 increments of a field that shares a cache line with
 * the field the observer writes last in onSubscribe (so that the subscriber's following
 * `downstream.lazySet(observer)` queues up behind a slow store), and then disposes.
 * Only public API is used; the orchestration merely widens the window of the natural race.
 * r1 = "dispose() was called", r2 = "hasObservers() afterwards".
 */
@JCStressTest
@Outcome(id = "true, true", expect = Expect.ACCEPTABLE_INTERESTING, desc = "disposed, yet hasObservers() == true")
@Outcome(expect = Expect.ACCEPTABLE, desc = "consistent")
@State
public class RxUnicastSubjectStaleObserverAligned {
    private static int seed;                       // written by the disposer thread only

    private final UnicastSubject<Integer> subject = UnicastSubject.create(8);
    private volatile Disposable handle;
    private volatile boolean go;
    private int hot;                               // disposer's scratch field
    private int last;                              // observer's last store in onSubscribe

    @Actor
    public void subscriber() {
        subject.subscribe(new Observer<Integer>() {
            @Override public void onSubscribe(Disposable d) {
                handle = d;
                for (int i = 0; i < 4000 && !go; i++) { }
                last = 1;
            }
            @Override public void onNext(Integer t) { }
            @Override public void onError(Throwable e) { }
            @Override public void onComplete() { }
        });
    }

    @Actor
    public void disposer(ZZ_Result r) {
        Disposable d = null;
        for (int i = 0; i < 4000 && (d = handle) == null; i++) { }
        if (d == null) {
            go = true;
            return;
        }
        subject.hasObservers();
        int s = seed * 1103515245 + 12345;
        seed = s;
        int n = s >>> 26;
        go = true;
        for (int i = 0; i < n; i++) { hot++; }
        d.dispose();
        r.r1 = true;
    }

    @Arbiter
    public void arbiter(ZZ_Result r) {
        r.r2 = subject.hasObservers();
    }
}
