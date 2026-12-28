package ai.chat2db.community.tools.util;

/**
 * Stub for the hunt: the upstream class reads the product configuration; only {@code getEnvBasePath()} is referenced,
 * by the no-argument constructor of {@code FileResultSnapshotStore}, which the tests do not use.
 */
public class ConfigUtils {

    public static String getEnvBasePath() {
        throw new UnsupportedOperationException("stub: the tests pass the snapshot directory explicitly");
    }
}
