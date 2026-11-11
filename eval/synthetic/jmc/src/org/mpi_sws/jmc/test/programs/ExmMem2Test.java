package org.mpi_sws.jmc.test.programs;


import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;

class ExpMem2 {

    private volatile int x = 0;

    public void update() {
        x = x + 1;
    }
}


public class ExmMem2Test {

    private void expMem2_4() {
        ExpMem2 b = new ExpMem2();

        var main = new Thread( () -> b.update() );
        var after = new Thread( () -> b.update() );
        var t1 = new Thread( () -> b.update() );
        var t2 = new Thread( () -> b.update() );
        var t3 = new Thread( () -> b.update() );
        var t4 = new Thread( () -> b.update() );


        main.start();
        t1.start();
        t2.start();
        t3.start();
        t4.start();

        try {
            t1.join();
            t2.join();
            t3.join();
            t4.join();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }

        after.start();

        try {
            main.join();
            after.join();
        } catch (InterruptedException e) {}
    }

    private void expMem2_5() {
        ExpMem2 b = new ExpMem2();

        var main = new Thread( () -> b.update() );
        var after = new Thread( () -> b.update() );
        var t1 = new Thread( () -> b.update() );
        var t2 = new Thread( () -> b.update() );
        var t3 = new Thread( () -> b.update() );
        var t4 = new Thread( () -> b.update() );
        var t5 = new Thread( () -> b.update() );


        main.start();
        t1.start();
        t2.start();
        t3.start();
        t4.start();
        t5.start();

        try {
            t1.join();
            t2.join();
            t3.join();
            t4.join();
            t5.join();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }

        after.start();

        try {
            main.join();
            after.join();
        } catch (InterruptedException e) {}
    }


    private void expMem2_6() {
        ExpMem2 b = new ExpMem2();

        var main = new Thread( () -> b.update() );
        var after = new Thread( () -> b.update() );
        var t1 = new Thread( () -> b.update() );
        var t2 = new Thread( () -> b.update() );
        var t3 = new Thread( () -> b.update() );
        var t4 = new Thread( () -> b.update() );
        var t5 = new Thread( () -> b.update() );
        var t6 = new Thread( () -> b.update() );


        main.start();
        t1.start();
        t2.start();
        t3.start();
        t4.start();

        try {
            t1.join();
            t2.join();
            t3.join();
            t4.join();
            t5.join();
            t6.join();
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
    @JmcExpectExecutions(20736)
    public void runExpMem2_4() {
        expMem2_4();
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1_000_000)
    @JmcTrustStrategy
    @JmcExpectExecutions(705600)
    public void runExpMem2_5() {
        expMem2_5();
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1_000_000)
    @JmcTrustStrategy
    @JmcExpectExecutions(33_177_600)
    public void runExpMem2_6() {
        expMem2_6();
    }
}