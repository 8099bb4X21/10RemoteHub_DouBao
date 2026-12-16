package org.remotehub.android.shizuku;

interface IShizukuInputService {
    void destroy() = 16777114;
    boolean ping() = 1;
    int getUid() = 2;
    String tapKeys(in String[] tokens) = 3;
}
