// STUB (bug hunt): the real RuleNodeId (common/data) carries Jackson/Swagger annotations. It is only referenced by the
// profiler code of TbMsgPackProcessingContext, which the tests do not run (the profiler is off without a debug logger).
package org.thingsboard.server.common.data.id;

import java.util.UUID;

public final class RuleNodeId {
    private final UUID id;

    public RuleNodeId(UUID id) {
        this.id = id;
    }

    public UUID getId() {
        return id;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof RuleNodeId r && id.equals(r.id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }
}
