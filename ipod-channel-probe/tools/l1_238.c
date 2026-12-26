/* L1-238: write into a pre-created 0666 file (no O_CREAT) */
#include <fcntl.h>
#include <unistd.h>
#include <string.h>
__attribute__((constructor)) void init(void) {
    int fd = open("/data/local/tmp/l1_238.txt", O_WRONLY|O_TRUNC);
    if (fd >= 0) { write(fd, "ALIVE\n", 6); close(fd); }
    int fd2 = open("/data/local/tmp/smm_hijack_result.txt", O_WRONLY|O_APPEND);
    if (fd2 >= 0) { write(fd2, "L1_238 ALIVE\n", 13); close(fd2); }
}
