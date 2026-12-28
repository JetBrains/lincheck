// SPDX-FileCopyrightText: Copyright The ThingsBoard Authors
// SPDX-License-Identifier: Apache-2.0
package org.thingsboard.server.actors;

import lombok.Data;

@Data
public class TbActorSystemSettings {

    private final int actorThroughput;
    private final int schedulerPoolSize;
    private final int maxActorInitAttempts; public TbActorSystemSettings(int actorThroughput, int schedulerPoolSize, int maxActorInitAttempts) { this.actorThroughput = actorThroughput; this.schedulerPoolSize = schedulerPoolSize; this.maxActorInitAttempts = maxActorInitAttempts; } public int getActorThroughput() { return this.actorThroughput; } public int getSchedulerPoolSize() { return this.schedulerPoolSize; } public int getMaxActorInitAttempts() { return this.maxActorInitAttempts; }

}
