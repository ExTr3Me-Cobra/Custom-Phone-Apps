/* Launcher for every process BoxRun starts in the box's outer layer (as builder): installs a seccomp
   filter that refuses vsock sockets (the host channel WSL leaves open to the outer layer), then
   execs the given program. The filter is inherited by everything it starts and can't be removed.
   WSL's own init keeps its channel; nothing started through here can open a new one.
   Build: cc -O2 -static novsock.c -lseccomp */
#define _GNU_SOURCE
#include <seccomp.h>
#include <errno.h>
#include <stdio.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <unistd.h>
int main(int argc, char **argv) {
    if (argc < 2 || argv[1][0] != '/') { fputs("usage: novsock /abs/program [args]\n", stderr); return 2; }
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0)) return 3;
    scmp_filter_ctx c = seccomp_init(SCMP_ACT_ALLOW);
    if (!c) return 3;
    seccomp_attr_set(c, SCMP_FLTATR_ACT_BADARCH, SCMP_ACT_KILL_PROCESS);
    if (seccomp_rule_add(c, SCMP_ACT_ERRNO(EACCES), SCMP_SYS(socket), 1, SCMP_A0(SCMP_CMP_EQ, AF_VSOCK))) return 3;
    if (seccomp_rule_add(c, SCMP_ACT_ERRNO(EACCES), SCMP_SYS(socketpair), 1, SCMP_A0(SCMP_CMP_EQ, AF_VSOCK))) return 3;
    /* io_uring can open sockets without socket(2) (IORING_OP_SOCKET): not needed outside the job sandbox. */
    if (seccomp_rule_add(c, SCMP_ACT_ERRNO(EPERM), SCMP_SYS(io_uring_setup), 0)) return 3;
    if (seccomp_rule_add(c, SCMP_ACT_ERRNO(EPERM), SCMP_SYS(io_uring_enter), 0)) return 3;
    if (seccomp_rule_add(c, SCMP_ACT_ERRNO(EPERM), SCMP_SYS(io_uring_register), 0)) return 3;
    if (seccomp_load(c)) return 3;
    seccomp_release(c);
    execv(argv[1], argv + 1);
    return 4;
}
