package io.floci.aws.core.common.docker;

/**
 * Hunt stub of floci's sidecar HTTP health probe (an HTTP GET to the container): every container is healthy at once.
 * PerKeyContainerPool calls it only to decide whether a tracked container can be reused and to wait for a new one.
 */
public final class SidecarHealthHelper {

    private SidecarHealthHelper() {
    }

    public static boolean probeHealth(String baseUrl, String healthPath) {
        return true;
    }

    public static void waitForHealth(String baseUrl, String healthPath) {
    }
}
