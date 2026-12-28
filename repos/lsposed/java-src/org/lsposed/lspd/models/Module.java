package org.lsposed.lspd.models;

import org.lsposed.lspd.service.ILSPInjectedModuleService;

/** Stub of the parcelable org.lsposed.lspd.models.Module (Module.aidl), without applicationInfo. */
public class Module {
    public String packageName;
    public int appId;
    public String apkPath;
    public PreLoadedApk file;
    public ILSPInjectedModuleService service;
}
