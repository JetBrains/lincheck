/*
 * HUNT STUB, not upstream code. Only the method AbstractObjectCache calls (never reached in the tests).
 */
package org.jkiss.dbeaver.model.sql;

import org.jkiss.dbeaver.model.DBPIdentifierCase;

public interface SQLDialect {
    DBPIdentifierCase storesUnquotedCase();
}
