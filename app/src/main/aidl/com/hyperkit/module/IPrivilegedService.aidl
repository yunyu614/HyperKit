package com.hyperkit.module;

import com.hyperkit.module.IShellResult;

interface IPrivilegedService {
    IShellResult exec(String command, long timeoutMs);
    IShellResult execScript(String script, long timeoutMs);
    void destroy();
    int getUid();
}
