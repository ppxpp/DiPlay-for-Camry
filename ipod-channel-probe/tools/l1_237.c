/* L1-237: minimal constructor probe — only libc open/write/close */
#include <fcntl.h>
#include <unistd.h>
#include <string.h>
#include <stdio.h>
__attribute__((constructor)) void init(void) {
    int fd = open("/data/local/tmp/l1_237.txt", O_CREAT|O_TRUNC|O_WRONLY, 0666);
    if (fd >= 0) {
        char b[128];
        int n = snprintf(b, sizeof b, "alive pid=%d\n", (int)getpid());
        write(fd, b, n);
        close(fd);
    }
    /* second marker without libc formatting */
    int fd2 = open("/data/local/tmp/l1_237b.txt", O_CREAT|O_TRUNC|O_WRONLY, 0666);
    if (fd2 >= 0) { write(fd2, "X", 1); close(fd2); }
}
