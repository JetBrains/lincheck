/*
 * HUNT STUB, not upstream code. A trimmed copy of org.jkiss.dbeaver.model.net.DBWHandlerConfiguration: the data
 * source and the property map, with getDataSource/setDataSource, getProperty, getBooleanProperty and setProperty
 * written exactly as upstream (DBWHandlerConfiguration.java:108-115, 166-202). The descriptor, credentials,
 * secure properties and JSON loading are left out (they need the platform registry).
 */
package org.jkiss.dbeaver.model.net;

import org.jkiss.dbeaver.model.DBPDataSourceContainer;
import org.jkiss.utils.CommonUtils;

import java.util.LinkedHashMap;
import java.util.Map;

public class DBWHandlerConfiguration {
    private transient DBPDataSourceContainer dataSource;
    private final Map<String, Object> properties = new LinkedHashMap<>();

    public DBWHandlerConfiguration(DBPDataSourceContainer dataSource) {
        this.dataSource = dataSource;
    }

    public DBPDataSourceContainer getDataSource() {
        return dataSource;
    }

    public void setDataSource(DBPDataSourceContainer dataSource) {
        this.dataSource = dataSource;
    }

    public Object getProperty(String name) {
        return this.properties.get(name);
    }

    public boolean getBooleanProperty(String name) {
        return this.getBooleanProperty(name, false);
    }

    public boolean getBooleanProperty(String name, boolean defValue) {
        return CommonUtils.getBoolean(this.properties.get(name), defValue);
    }

    public void setProperty(String name, Object value) {
        if (value == null) {
            this.properties.remove(name);
        } else {
            this.properties.put(name, value);
        }
    }
}
