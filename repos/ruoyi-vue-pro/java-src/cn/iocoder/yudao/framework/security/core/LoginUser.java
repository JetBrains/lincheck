package cn.iocoder.yudao.framework.security.core;

import cn.hutool.core.map.MapUtil;
import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 登录用户信息
 *
 * @author 芋道源码
 */
@Data
public class LoginUser {

    public static final String INFO_KEY_NICKNAME = "nickname";
    public static final String INFO_KEY_DEPT_ID = "deptId";

    /**
     * 用户编号
     */
    private Long id;
    /**
     * 用户类型
     *
     * 关联 {@link UserTypeEnum}
     */
    private Integer userType;
    /**
     * 额外的用户信息
     */
    private Map<String, String> info;
    /**
     * 租户编号
     */
    private Long tenantId;
    /**
     * 授权范围
     */
    private List<String> scopes;
    /**
     * 过期时间
     */
    private LocalDateTime expiresTime;

    // ========== 上下文 ==========
    /**
     * 上下文字段，不进行持久化
     *
     * 1. 用于基于 LoginUser 维度的临时缓存
     */
    @JsonIgnore
    private Map<String, Object> context;
    /**
     * 访问的租户编号
     */
    private Long visitTenantId;

    public void setContext(String key, Object value) {
        if (context == null) {
            context = new HashMap<>();
        }
        context.put(key, value);
    }

    public <T> T getContext(String key, Class<T> type) {
        return MapUtil.get(context, key, type);
    }
    public Long getId() { return this.id; } public void setId(Long id) { this.id = id; } public Integer getUserType() { return this.userType; } public void setUserType(Integer userType) { this.userType = userType; } public Map<String, String> getInfo() { return this.info; } public void setInfo(Map<String, String> info) { this.info = info; } public Long getTenantId() { return this.tenantId; } public void setTenantId(Long tenantId) { this.tenantId = tenantId; } public List<String> getScopes() { return this.scopes; } public void setScopes(List<String> scopes) { this.scopes = scopes; } public LocalDateTime getExpiresTime() { return this.expiresTime; } public void setExpiresTime(LocalDateTime expiresTime) { this.expiresTime = expiresTime; } public Map<String, Object> getContext() { return this.context; } public void setContext(Map<String, Object> context) { this.context = context; } public Long getVisitTenantId() { return this.visitTenantId; } public void setVisitTenantId(Long visitTenantId) { this.visitTenantId = visitTenantId; } 
}
