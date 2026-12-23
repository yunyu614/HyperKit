package com.hyperkit.module;

interface IShellResult {
    int getCode();
    String getStdout();
    String getStderr();
}
