package io.dataease.ai.dao.entity;

// STUB (bug hunt): the upstream entity (core/core-backend/.../ai/dao/entity/CoreAiSetting.java) and its
// superclass AiConfigEntity are JPA entities whose accessors Lombok generates (@Getter/@Setter); hunt-javac runs
// javac with -proc:none, so this stub declares, by hand, the fields AiAdmission reads with the accessors Lombok
// would generate. No behaviour beyond plain getters and setters.
public class CoreAiSetting {
    private Long id = 1L;
    private Long rowVersion = 0L;
    private Long revision = 1L;
    private Integer interactiveTimeoutSeconds;
    private Integer interactiveMaxWaitSeconds;
    private Integer interactiveConcurrency;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getRowVersion() { return rowVersion; }
    public void setRowVersion(Long rowVersion) { this.rowVersion = rowVersion; }
    public Long getRevision() { return revision; }
    public void setRevision(Long revision) { this.revision = revision; }
    public Integer getInteractiveTimeoutSeconds() { return interactiveTimeoutSeconds; }
    public void setInteractiveTimeoutSeconds(Integer v) { this.interactiveTimeoutSeconds = v; }
    public Integer getInteractiveMaxWaitSeconds() { return interactiveMaxWaitSeconds; }
    public void setInteractiveMaxWaitSeconds(Integer v) { this.interactiveMaxWaitSeconds = v; }
    public Integer getInteractiveConcurrency() { return interactiveConcurrency; }
    public void setInteractiveConcurrency(Integer v) { this.interactiveConcurrency = v; }
}
