package io.floci.aws.config;

/**
 * Hunt stub of floci's configuration mapping: only the two limits LambdaConcurrencyLimiter's injected constructor
 * reads. The tests use the limiter's constructor with explicit limits.
 */
public interface EmulatorConfig {
    ServicesConfig services();

    interface ServicesConfig {
        LambdaServiceConfig lambda();
    }

    interface LambdaServiceConfig {
        int regionConcurrencyLimit();

        int unreservedConcurrencyMin();
    }
}
