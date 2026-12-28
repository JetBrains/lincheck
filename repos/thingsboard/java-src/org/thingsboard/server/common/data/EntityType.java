// STUB (bug hunt): the real enum (common/data) pulls in commons-lang3 and Lombok-generated code. The tested
// classes use EntityType only as an opaque value in interface signatures (TbActorId, TbActorCtx).
package org.thingsboard.server.common.data;

public enum EntityType {
    TENANT, DEVICE, RULE_CHAIN, RULE_NODE
}
