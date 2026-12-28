// STUB (bug hunt): the real TenantId (common/data) carries Jackson/Swagger annotations and a static soft cache.
// TbMsgPackProcessingContext only uses it as a key of exceptionsMap; equality by UUID is kept.
package org.thingsboard.server.common.data.id;

import java.util.UUID;

public final class TenantId {
    private final UUID id;

    public TenantId(UUID id) {
        this.id = id;
    }

    public UUID getId() {
        return id;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof TenantId t && id.equals(t.id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }
}
