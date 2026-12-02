/* Writes the seccomp BPF filter the build runs under (bubblewrap --seccomp FD).
   Base: deny what container runtimes deny, plus what the red-team reviews asked for.
   Non-native architectures (i386, x32) are killed. Build: cc seccomp-gen.c -lseccomp */
#define _GNU_SOURCE
#include <seccomp.h>
#include <stdio.h>
#include <errno.h>
#include <sched.h>
#include <sys/socket.h>
#include <fcntl.h>
int main(int argc, char **argv) {
    scmp_filter_ctx c = seccomp_init(SCMP_ACT_ALLOW);
    if (!c) return 1;
    seccomp_attr_set(c, SCMP_FLTATR_ACT_BADARCH, SCMP_ACT_KILL_PROCESS);
    const char *deny[] = {
        "mount", "umount2", "fsopen", "fsconfig", "fsmount", "fspick", "move_mount", "open_tree",
        "mount_setattr", "pivot_root", "chroot", "bpf", "userfaultfd", "io_uring_setup",
        "io_uring_enter", "io_uring_register", "keyctl", "add_key", "request_key",
        "perf_event_open", "ptrace", "process_vm_readv", "process_vm_writev", "unshare", "setns",
        "init_module", "finit_module", "delete_module", "kexec_load", "kexec_file_load",
        "open_by_handle_at", "name_to_handle_at", "socketcall", "acct", "swapon", "swapoff",
        "reboot", "syslog", "quotactl", "lookup_dcookie", "vhangup", "iopl", "ioperm",
        "personality", "uselib", "nfsservctl", "fanotify_init", "kcmp",
        "landlock_create_ruleset", "memfd_secret",
    };
    for (unsigned i = 0; i < sizeof deny / sizeof *deny; i++) {
        int n = seccomp_syscall_resolve_name(deny[i]);
        if (n != __NR_SCMP_ERROR) seccomp_rule_add(c, SCMP_ACT_ERRNO(EPERM), n, 0);
    }
    /* clone3 can't be filtered by flags: make glibc fall back to clone. */
    seccomp_rule_add(c, SCMP_ACT_ERRNO(ENOSYS), SCMP_SYS(clone3), 0);
    /* clone with any namespace flag. */
    const unsigned long ns[] = {CLONE_NEWNS, CLONE_NEWUTS, CLONE_NEWIPC, CLONE_NEWUSER,
                                CLONE_NEWPID, CLONE_NEWNET, CLONE_NEWCGROUP};
    for (unsigned i = 0; i < sizeof ns / sizeof *ns; i++)
        seccomp_rule_add(c, SCMP_ACT_ERRNO(EPERM), SCMP_SYS(clone), 1, SCMP_A0(SCMP_CMP_MASKED_EQ, ns[i], ns[i]));
    /* vsock sockets (host channel) and raw/packet sockets. */
    seccomp_rule_add(c, SCMP_ACT_ERRNO(EACCES), SCMP_SYS(socket), 1, SCMP_A0(SCMP_CMP_EQ, AF_VSOCK));
    seccomp_rule_add(c, SCMP_ACT_ERRNO(EACCES), SCMP_SYS(socket), 1, SCMP_A0(SCMP_CMP_EQ, AF_PACKET));
    seccomp_rule_add(c, SCMP_ACT_ERRNO(EACCES), SCMP_SYS(socket), 1, SCMP_A0(SCMP_CMP_EQ, AF_NETLINK));
    FILE *f = fopen(argc > 1 ? argv[1] : "seccomp.bpf", "wb");
    if (!f) return 1;
    int r = seccomp_export_bpf(c, fileno(f));
    fclose(f);
    return r == 0 ? 0 : 1;
}
