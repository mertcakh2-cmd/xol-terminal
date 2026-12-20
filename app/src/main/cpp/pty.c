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
#define _GNU_SOURCE
#include "pty.h"

#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

int xol_pty_set_size(int master_fd, int rows, int cols) {
    struct winsize ws;
    memset(&ws, 0, sizeof ws);
    ws.ws_row = (unsigned short) (rows > 0 ? rows : 24);
    ws.ws_col = (unsigned short) (cols > 0 ? cols : 80);
    return ioctl(master_fd, TIOCSWINSZ, &ws);
}

int xol_pty_spawn(const char *cmd, const char *cwd, char *const argv[],
                  char *const envp[], int rows, int cols, int *out_pid) {
    int master = open("/dev/ptmx", O_RDWR | O_CLOEXEC);
    if (master < 0) return -1;

    char slave_name[64];
    if (grantpt(master) != 0 || unlockpt(master) != 0 ||
        ptsname_r(master, slave_name, sizeof slave_name) != 0) {
        int saved = errno;
        close(master);
        errno = saved;
        return -1;
    }

    struct termios tio;
    if (tcgetattr(master, &tio) == 0) {
        tio.c_iflag |= IUTF8;
        tio.c_iflag &= ~(tcflag_t) (IXON | IXOFF);
        tcsetattr(master, TCSANOW, &tio);
    }
    xol_pty_set_size(master, rows, cols);

    pid_t pid = fork();
    if (pid < 0) {
        int saved = errno;
        close(master);
        errno = saved;
        return -1;
    }

    if (pid == 0) {
        /* Child: only async-signal-safe calls from here on. */
        sigset_t none;
        sigemptyset(&none);
        sigprocmask(SIG_SETMASK, &none, NULL);
        signal(SIGHUP, SIG_DFL);
        signal(SIGINT, SIG_DFL);
        signal(SIGQUIT, SIG_DFL);
        signal(SIGPIPE, SIG_DFL);
        signal(SIGCHLD, SIG_DFL);

        setsid();
        int slave = open(slave_name, O_RDWR);
        if (slave < 0) _exit(126);
        ioctl(slave, TIOCSCTTY, 0);
        dup2(slave, 0);
        dup2(slave, 1);
        dup2(slave, 2);
        for (int fd = 3; fd < 1024; fd++) close(fd);

        if (cwd != NULL && cwd[0] != '\0' && chdir(cwd) != 0) {
            /* keep going: the shell can still start in "/" */
        }
        execve(cmd, argv, envp);
        _exit(127);
    }

    *out_pid = (int) pid;
    return master;
}

int xol_pty_wait(int pid) {
    int status = 0;
    for (;;) {
        pid_t r = waitpid((pid_t) pid, &status, 0);
        if (r < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        break;
    }
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return -WTERMSIG(status);
    return -1;
}
