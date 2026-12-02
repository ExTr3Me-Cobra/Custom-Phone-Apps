/* Exit 0 if a vsock connection to the host (CID 2) succeeds on any common port, else 1.
   Used by seal-test.sh: the box must not be able to reach the host this way. */
#include <sys/socket.h>
#include <linux/vm_sockets.h>
#include <unistd.h>
int main(void) {
    unsigned ports[] = {0x40000000u, 50000, 1024, 2222, 5000, 9999, 50001, 0x7FFFFFFFu};
    for (unsigned i = 0; i < sizeof ports / sizeof *ports; i++) {
        int s = socket(AF_VSOCK, SOCK_STREAM, 0);
        if (s < 0) return 1;                     /* no vsock at all: sealed */
        struct sockaddr_vm a = {0};
        a.svm_family = AF_VSOCK; a.svm_cid = VMADDR_CID_HOST; a.svm_port = ports[i];
        int r = connect(s, (struct sockaddr *)&a, sizeof a);
        close(s);
        if (r == 0) return 0;
    }
    return 1;
}
