package org.mpi_sws.jmc.test.programs;


import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;

class LastZero {
    // Loops need to be unrolled, as jmc crashes otherwise

    private int value0 = 0;
    private int value1 = 0;
    private int value2 = 0;
    private int value3 = 0;
    private int value4 = 0;
    private int value5 = 0;
    private int value6 = 0;
    private int value7 = 0;
    private int value8 = 0;
    private int value9 = 0;
    private int value10 = 0;
    private int value11 = 0;
    private int value12 = 0;
    private int value13 = 0;
    private int value14 = 0;
    private int value15 = 0;

    public void read15() {
        int x15 = value15;
        if(x15 != 0){
            int x14 = value14;
            if(x14 != 0){
                int x13 = value13;
                if(x13 != 0){
                    int x12 = value12;
                    if(x12 != 0){
                        int x11 = value11;
                        if(x11 != 0){
                            int x10 = value10;
                            if(x10 != 0){
                                int x9 = value9;
                                if(x9 != 0){
                                    int x8 = value8;
                                    if(x8 != 0){
                                        int x7 = value7;
                                        if(x7 != 0){
                                            int x6 = value6;
                                            if(x6 != 0){
                                                int x5 = value5;
                                                if(x5 != 0){
                                                    int x4 = value4;
                                                    if(x4 != 0){
                                                        int x3 = value3;
                                                        if(x3 != 0){
                                                            int x2 = value2;
                                                            if(x2 != 0){
                                                                int x1 = value1;
                                                                if(x1 != 0){
                                                                    int x0 = value0;
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    public void read13() {
        int x13 = value13;
        if(x13 != 0){
            int x12 = value12;
            if(x12 != 0){
                int x11 = value11;
                if(x11 != 0){
                    int x10 = value10;
                    if(x10 != 0){
                        int x9 = value9;
                        if(x9 != 0){
                            int x8 = value8;
                            if(x8 != 0){
                                int x7 = value7;
                                if(x7 != 0){
                                    int x6 = value6;
                                    if(x6 != 0){
                                        int x5 = value5;
                                        if(x5 != 0){
                                            int x4 = value4;
                                            if(x4 != 0){
                                                int x3 = value3;
                                                if(x3 != 0){
                                                    int x2 = value2;
                                                    if(x2 != 0){
                                                        int x1 = value1;
                                                        if(x1 != 0){
                                                            int x0 = value0;
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    public void read10() {
        int x10 = value10;
        if(x10 != 0){
            int x9 = value9;
            if(x9 != 0){
                int x8 = value8;
                if(x8 != 0){
                    int x7 = value7;
                    if(x7 != 0){
                        int x6 = value6;
                        if(x6 != 0){
                            int x5 = value5;
                            if(x5 != 0){
                                int x4 = value4;
                                if(x4 != 0){
                                    int x3 = value3;
                                    if(x3 != 0){
                                        int x2 = value2;
                                        if(x2 != 0){
                                            int x1 = value1;
                                            if(x1 != 0){
                                                int x0 = value0;
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    public void read5() {
        int x5 = value5;
        if(x5 != 0){
            int x4 = value4;
            if(x4 != 0){
                int x3 = value3;
                if(x3 != 0){
                    int x2 = value2;
                    if(x2 != 0){
                        int x1 = value1;
                        if(x1 != 0){
                            int x0 = value0;
                        }
                    }
                }
            }
        }
    }

    public void write1()  { value1  = value0 + 1; }
    public void write2()  { value2  = value1 + 1; }
    public void write3()  { value3  = value2 + 1; }
    public void write4()  { value4  = value3 + 1; }
    public void write5()  { value5  = value4 + 1; }
    public void write6()  { value6  = value5 + 1; }
    public void write7()  { value7  = value6 + 1; }
    public void write8()  { value8  = value7 + 1; }
    public void write9()  { value9  = value8 + 1; }
    public void write10() { value10 = value9 + 1; }
    public void write11() { value11 = value10 + 1; }
    public void write12() { value12 = value11 + 1; }
    public void write13() { value13 = value12 + 1; }
    public void write14() { value14 = value13 + 1; }
    public void write15() { value15 = value14 + 1; }
}


public class LastZeroTest {

    private void lastZeroTest10() {
        LastZero b = new LastZero();

        var r   = new Thread( () -> b.read10() );
        var w1  = new Thread( () -> b.write1() );
        var w2  = new Thread( () -> b.write2() );
        var w3  = new Thread( () -> b.write3() );
        var w4  = new Thread( () -> b.write4() );
        var w5  = new Thread( () -> b.write5() );
        var w6  = new Thread( () -> b.write6() );
        var w7  = new Thread( () -> b.write7() );
        var w8  = new Thread( () -> b.write8() );
        var w9  = new Thread( () -> b.write9() );
        var w10 = new Thread( () -> b.write10() );

        r.start();
        w1.start();
        w2.start();
        w3.start();
        w4.start();
        w5.start();
        w6.start();
        w7.start();
        w8.start();
        w9.start();
        w10.start();


        try {
            r.join();
            w1.join();
            w2.join();
            w3.join();
            w4.join();
            w5.join();
            w6.join();
            w7.join();
            w8.join();
            w9.join();
            w10.join();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    private void lastZeroTest13() {
        LastZero b = new LastZero();

        var r   = new Thread( () -> b.read13() );
        var w1  = new Thread( () -> b.write1() );
        var w2  = new Thread( () -> b.write2() );
        var w3  = new Thread( () -> b.write3() );
        var w4  = new Thread( () -> b.write4() );
        var w5  = new Thread( () -> b.write5() );
        var w6  = new Thread( () -> b.write6() );
        var w7  = new Thread( () -> b.write7() );
        var w8  = new Thread( () -> b.write8() );
        var w9  = new Thread( () -> b.write9() );
        var w10 = new Thread( () -> b.write10() );
        var w11 = new Thread( () -> b.write11() );
        var w12 = new Thread( () -> b.write12() );
        var w13 = new Thread( () -> b.write13() );

        r.start();
        w1.start();
        w2.start();
        w3.start();
        w4.start();
        w5.start();
        w6.start();
        w7.start();
        w8.start();
        w9.start();
        w10.start();
        w11.start();
        w12.start();
        w13.start();


        try {
            r.join();
            w1.join();
            w2.join();
            w3.join();
            w4.join();
            w5.join();
            w6.join();
            w7.join();
            w8.join();
            w9.join();
            w10.join();
            w11.join();
            w12.join();
            w13.join();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    private void lastZeroTest15() {
        LastZero b = new LastZero();

        var r   = new Thread( () -> b.read15() );
        var w1  = new Thread( () -> b.write1() );
        var w2  = new Thread( () -> b.write2() );
        var w3  = new Thread( () -> b.write3() );
        var w4  = new Thread( () -> b.write4() );
        var w5  = new Thread( () -> b.write5() );
        var w6  = new Thread( () -> b.write6() );
        var w7  = new Thread( () -> b.write7() );
        var w8  = new Thread( () -> b.write8() );
        var w9  = new Thread( () -> b.write9() );
        var w10 = new Thread( () -> b.write10() );
        var w11 = new Thread( () -> b.write11() );
        var w12 = new Thread( () -> b.write12() );
        var w13 = new Thread( () -> b.write13() );
        var w14 = new Thread( () -> b.write14() );
        var w15 = new Thread( () -> b.write15() );

        r.start();
        w1.start();
        w2.start();
        w3.start();
        w4.start();
        w5.start();
        w6.start();
        w7.start();
        w8.start();
        w9.start();
        w10.start();
        w11.start();
        w12.start();
        w13.start();
        w14.start();
        w15.start();


        try {
            r.join();
            w1.join();
            w2.join();
            w3.join();
            w4.join();
            w5.join();
            w6.join();
            w7.join();
            w8.join();
            w9.join();
            w10.join();
            w11.join();
            w12.join();
            w13.join();
            w14.join();
            w15.join();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1_000_000)
    @JmcTrustStrategy
    @JmcExpectExecutions(3328)
    public void runLastZeroTest10() {
        lastZeroTest10();
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1_000_000)
    @JmcTrustStrategy
    @JmcExpectExecutions(32768)
    public void runLastZeroTest13() {
        lastZeroTest13();
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1_000_000)
    @JmcTrustStrategy
    @JmcExpectExecutions(147456)
    public void runLastZeroTest15() {
        lastZeroTest15();
    }

}