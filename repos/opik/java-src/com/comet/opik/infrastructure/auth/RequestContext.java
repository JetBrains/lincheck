// STUB of upstream apps/opik-backend/src/main/java/com/comet/opik/infrastructure/auth/RequestContext.java
// (comet-ml/opik@25d8c05d): a request-scoped Lombok @Data bean. Only what AsyncUtils' setRequestContext(..) overloads
// reference is kept (constants and getters), so that AsyncUtils compiles; the tests never call those overloads.
package com.comet.opik.infrastructure.auth;

import com.comet.opik.api.Visibility;

public class RequestContext {

    public static final String USER_NAME = "userName";
    public static final String WORKSPACE_NAME = "workspaceName";
    public static final String WORKSPACE_ID = "workspaceId";
    public static final String ORGANIZATION_ID = "organizationId";
    public static final String COMET_CREDENTIALS = "cometCredentials";
    public static final String VISIBILITY = "visibility";
    public static final String CIPX_DEVICE_ID = "cipxDeviceId";

    private String userName;
    private String workspaceId;
    private String workspaceName;
    private Visibility visibility;
    private String cipxDeviceId;
    private Object cometCredentials;

    public String getUserName() { return userName; }
    public String getWorkspaceId() { return workspaceId; }
    public String getWorkspaceName() { return workspaceName; }
    public Visibility getVisibility() { return visibility; }
    public String getCipxDeviceId() { return cipxDeviceId; }
    public Object getCometCredentials() { return cometCredentials; }
}
