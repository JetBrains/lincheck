package io.floci.aws.core.common.docker;

import java.io.Closeable;

/**
 * Hunt stub of floci's Docker container manager: only the two methods PerKeyContainerPool calls. The real ones stop
 * and remove a Docker container; the test subclasses this stub to record which containers were stopped.
 */
public class ContainerLifecycleManager {
    public void stopAndRemove(String containerId, Closeable logStream) {
    }

    public void stopAndRemoveStrict(String containerId, Closeable logStream) {
    }
}
