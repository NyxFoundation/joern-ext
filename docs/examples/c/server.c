#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static void handle(const char *name) {
    char cmd[256];
    strcpy(cmd, "ls -l ");
    strcat(cmd, name);
    system(cmd);
}

int main(int argc, char **argv) {
    if (argc > 1) handle(argv[1]);
    return 0;
}
