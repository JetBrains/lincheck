package org.mpi_sws.jmc.test.programs;


import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;

import java.util.concurrent.atomic.AtomicInteger;

class ExpMem {

    private AtomicInteger x = new AtomicInteger(0);
    private AtomicInteger y = new AtomicInteger(0);

    public void updateX() {
        x.getAndIncrement();
    }
    public void updateY() {
        y.getAndIncrement();
    }
}


public class ExpMem1Test {

    private void expMem1_7() {
        ExpMem b = new ExpMem();

        var main = new Thread( () -> b.updateX() );
        var after = new Thread( () -> b.updateX() );
        var t1 = new Thread( () -> b.updateY() );
        var t2 = new Thread( () -> b.updateY() );
        var t3 = new Thread( () -> b.updateY() );
        var t4 = new Thread( () -> b.updateY() );
        var t5 = new Thread( () -> b.updateY() );
        var t6 = new Thread( () -> b.updateY() );
        var t7 = new Thread( () -> b.updateY() );


        main.start();
        t1.start();
        t2.start();
        t3.start();
        t4.start();
        t5.start();
        t6.start();
        t7.start();

        try {
            t1.join();
            t2.join();
            t3.join();
            t4.join();
            t5.join();
            t6.join();
            t7.join();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }

        after.start();

        try {
            main.join();
            after.join();
        } catch (InterruptedException e) {}
    }


    private void expMem1_8() {
        ExpMem b = new ExpMem();

        var main = new Thread( () -> b.updateX() );
        var after = new Thread( () -> b.updateX() );
        var t1 = new Thread( () -> b.updateY() );
        var t2 = new Thread( () -> b.updateY() );
        var t3 = new Thread( () -> b.updateY() );
        var t4 = new Thread( () -> b.updateY() );
        var t5 = new Thread( () -> b.updateY() );
        var t6 = new Thread( () -> b.updateY() );
        var t7 = new Thread( () -> b.updateY() );
        var t8 = new Thread( () -> b.updateY() );


        main.start();
        t1.start();
        t2.start();
        t3.start();
        t4.start();
        t5.start();
        t6.start();
        t7.start();
        t8.start();

        try {
            t1.join();
            t2.join();
            t3.join();
            t4.join();
            t5.join();
            t6.join();
            t7.join();
            t8.join();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }

        after.start();

        try {
            main.join();
            after.join();
        } catch (InterruptedException e) {}
    }

    private void expMem1_9() {
        ExpMem b = new ExpMem();

        var main = new Thread( () -> b.updateX() );
        var after = new Thread( () -> b.updateX() );
        var t1 = new Thread( () -> b.updateY() );
        var t2 = new Thread( () -> b.updateY() );
        var t3 = new Thread( () -> b.updateY() );
        var t4 = new Thread( () -> b.updateY() );
        var t5 = new Thread( () -> b.updateY() );
        var t6 = new Thread( () -> b.updateY() );
        var t7 = new Thread( () -> b.updateY() );
        var t8 = new Thread( () -> b.updateY() );
        var t9 = new Thread( () -> b.updateY() );


        main.start();
        t1.start();
        t2.start();
        t3.start();
        t4.start();
        t5.start();
        t6.start();
        t7.start();
        t8.start();
        t9.start();

        try {
            t1.join();
            t2.join();
            t3.join();
            t4.join();
            t5.join();
            t6.join();
            t7.join();
            t8.join();
            t9.join();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }

        after.start();

        try {
            main.join();
            after.join();
        } catch (InterruptedException e) {}
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1_000_000)
    @JmcTrustStrategy
    @JmcExpectExecutions(10_080)
    public void runExpMem1_7() {
        expMem1_7();
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1_000_000)
    @JmcTrustStrategy
    @JmcExpectExecutions(80_640)
    public void runExpMem1_8() {
        expMem1_8();
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1_000_000)
    @JmcTrustStrategy
    @JmcExpectExecutions(725_760)
    public void runExpMem1_9() {
        expMem1_9();
    }

}