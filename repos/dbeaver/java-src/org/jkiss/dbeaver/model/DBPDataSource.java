/*
 * HUNT STUB, not upstream code. The upstream interface has dozens of methods; AbstractObjectCache only calls
 * getSQLDialect(). The tests' objects return no data source, so it is never called.
 */
package org.jkiss.dbeaver.model;

import org.jkiss.dbeaver.model.sql.SQLDialect;

public interface DBPDataSource {
    SQLDialect getSQLDialect();
}
