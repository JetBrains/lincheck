/*
 * HUNT STUB, not upstream code. AbstractSessionController uses a data source container only as an opaque
 * HashMap key (identity equals/hashCode) and returns the keys from getDataSources(); no method is called on it.
 */
package org.jkiss.dbeaver.model;

public interface DBPDataSourceContainer {
}
