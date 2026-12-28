/*
 * HUNT STUB, not upstream code. Only DBUtils.getObjectFullName, which AbstractObjectCache calls to build a debug
 * log message. Same result as the upstream method for an object that is not a DBPQualifiedObject and has no
 * data source (the only objects the tests create).
 */
package org.jkiss.dbeaver.model;

public final class DBUtils {
    private DBUtils() {
    }

    public static String getObjectFullName(DBPNamedObject object, DBPEvaluationContext context) {
        return object.getName();
    }
}
