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
#ifndef XOL_PTY_H
#define XOL_PTY_H

#ifdef __cplusplus
extern "C" {
#endif

/*
 * Spawn `cmd` (absolute path) on a fresh pseudo terminal.
 * Returns the pty master fd (>= 0) and stores the child pid in *out_pid,
 * or returns -1 on failure (errno is set).
 */
int xol_pty_spawn(const char *cmd, const char *cwd, char *const argv[],
                  char *const envp[], int rows, int cols, int *out_pid);

/* Resize the terminal attached to the master fd. Returns 0 on success. */
int xol_pty_set_size(int master_fd, int rows, int cols);

/*
 * Block until the child exits.
 * Returns the exit code, or -(signal number) if it was killed by a signal.
 */
int xol_pty_wait(int pid);

#ifdef __cplusplus
}
#endif

#endif /* XOL_PTY_H */
