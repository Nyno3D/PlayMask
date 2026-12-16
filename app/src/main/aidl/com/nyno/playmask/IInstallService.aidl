package com.nyno.playmask;

import android.os.ParcelFileDescriptor;

interface IInstallService {
    int createSession(
        String installerPackage,
        boolean allowDowngrade,
        boolean bypassLowTargetSdk,
        boolean grantAllPermissions
    ) = 1;
    String writeApk(int sessionId, String splitName, long sizeBytes, in ParcelFileDescriptor pfd) = 2;
    String commitSession(int sessionId) = 3;
    void abandonSession(int sessionId) = 4;
    String installObb(String packageName, String fileName, long sizeBytes, in ParcelFileDescriptor pfd) = 5;
    void destroy() = 16777114;
}