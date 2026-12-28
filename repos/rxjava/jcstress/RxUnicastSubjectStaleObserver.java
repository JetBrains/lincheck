package hunt;

import io.reactivex.rxjava3.core.Observer;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.subjects.UnicastSubject;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.ZZ_Result;

/**
 * UnicastSubject: one thread subscribes the single observer, another thread disposes the Disposable
 * that the observer received in onSubscribe (it waits for it with a bounded spin).
 * r1 = "dispose() was called", r2 = "hasObservers() afterwards".
 * "true, true": the only observer is disposed, yet the subject still reports (and references) it.
 */
@JCStressTest
@Outcome(id = "true, true", expect = Expect.ACCEPTABLE_INTERESTING, desc = "disposed, yet hasObservers() == true")
@Outcome(expect = Expect.ACCEPTABLE, desc = "consistent")
@State
public class RxUnicastSubjectStaleObserver {
    private final UnicastSubject<Integer> subject = UnicastSubject.create(8);
    private volatile Disposable handle;

    @Actor
    public void subscriber() {
        subject.subscribe(new Observer<Integer>() {
            @Override public void onSubscribe(Disposable d) { handle = d; }
            @Override public void onNext(Integer t) { }
            @Override public void onError(Throwable e) { }
            @Override public void onComplete() { }
        });
    }

    @Actor
    public void disposer(ZZ_Result r) {
        Disposable d = null;
        for (int i = 0; i < 2000 && (d = handle) == null; i++) { }
        if (d != null) {
            d.dispose();
            r.r1 = true;
        }
    }

    @Arbiter
    public void arbiter(ZZ_Result r) {
        r.r2 = subject.hasObservers();
    }
}
