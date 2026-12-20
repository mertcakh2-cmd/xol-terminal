/*
 * Copyright 2026 The Xol Terminal Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
#include <jni.h>

#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include <vector>

#include "pty.h"

namespace {

/* Copies a Java String[] into a NULL-terminated, malloc'd char* array. */
std::vector<char *> toCArray(JNIEnv *env, jobjectArray arr) {
    std::vector<char *> out;
    if (arr != nullptr) {
        jsize n = env->GetArrayLength(arr);
        for (jsize i = 0; i < n; i++) {
            auto js = (jstring) env->GetObjectArrayElement(arr, i);
            const char *utf = env->GetStringUTFChars(js, nullptr);
            out.push_back(strdup(utf));
            env->ReleaseStringUTFChars(js, utf);
            env->DeleteLocalRef(js);
        }
    }
    out.push_back(nullptr);
    return out;
}

void freeCArray(std::vector<char *> &v) {
    for (char *p : v) free(p);
    v.clear();
}

} // namespace

extern "C" {

/* Returns int[2] { masterFd, pid }, or null on failure. */
JNIEXPORT jintArray JNICALL
Java_dev_xol_terminal_pty_Native_spawn(JNIEnv *env, jclass, jstring jcmd, jstring jcwd,
                                       jobjectArray jargs, jobjectArray jenv,
                                       jint rows, jint cols) {
    const char *cmd = env->GetStringUTFChars(jcmd, nullptr);
    const char *cwd = jcwd != nullptr ? env->GetStringUTFChars(jcwd, nullptr) : nullptr;
    std::vector<char *> argv = toCArray(env, jargs);
    std::vector<char *> envp = toCArray(env, jenv);

    int pid = 0;
    int fd = xol_pty_spawn(cmd, cwd, argv.data(), envp.data(), rows, cols, &pid);

    env->ReleaseStringUTFChars(jcmd, cmd);
    if (cwd != nullptr) env->ReleaseStringUTFChars(jcwd, cwd);
    freeCArray(argv);
    freeCArray(envp);

    if (fd < 0) return nullptr;
    jintArray result = env->NewIntArray(2);
    jint values[2] = {fd, pid};
    env->SetIntArrayRegion(result, 0, 2, values);
    return result;
}

JNIEXPORT void JNICALL
Java_dev_xol_terminal_pty_Native_setSize(JNIEnv *, jclass, jint fd, jint rows, jint cols) {
    xol_pty_set_size(fd, rows, cols);
}

JNIEXPORT jint JNICALL
Java_dev_xol_terminal_pty_Native_waitFor(JNIEnv *, jclass, jint pid) {
    return xol_pty_wait(pid);
}

JNIEXPORT void JNICALL
Java_dev_xol_terminal_pty_Native_kill(JNIEnv *, jclass, jint pid, jint sig) {
    if (pid > 0) kill(pid, sig);
}

} // extern "C"
