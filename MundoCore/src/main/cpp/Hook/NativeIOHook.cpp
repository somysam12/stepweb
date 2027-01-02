#include "NativeIOHook.h"
#include "../SandHook/fake_dlfcn.h"
#include "../IO.h"
#include "../Log.h"
#include <fcntl.h>
#include <unistd.h>
#include <string.h>
#include <errno.h>

#define NTAG "hCore-NativeIO"

static const char* BLOCKED_PATHS[] = {
    "/dev/virtpipe-sec",
    "/dev/socket/qemu.emit",
    "ueventd.goldfish.rc",
    "ueventd.ranchu.rc",
    "/dev/goldfish_pipe",
    nullptr
};

typedef int (*openat_fn)(int, const char*, int, ...);
static openat_fn orig_openat64 = nullptr;

static int hook_openat64(int dirfd, const char *pathname, int flags, ...) {
    if (pathname == nullptr) {
        return orig_openat64(dirfd, pathname, flags);
    }

    for (int i = 0; BLOCKED_PATHS[i] != nullptr; i++) {
        if (strstr(pathname, BLOCKED_PATHS[i])) {
            ALOGD("[%s] BLOCK openat64: %s -> ENOENT", NTAG, pathname);
            errno = ENOENT;
            return -1;
        }
    }

    const char *redirected = IO::redirectPath(pathname);
    if (redirected != pathname) {
        ALOGD("[%s] REDIRECT openat64: %s => %s", NTAG, pathname, redirected);
        return orig_openat64(dirfd, redirected, flags);
    }

    return orig_openat64(dirfd, pathname, flags);
}

void NativeIOHook::init() {
    void *libc = fake_dlopen("libc.so", RTLD_NOW);
    if (!libc) {
        ALOGE("[%s] fake_dlopen libc.so FAILED", NTAG);
        return;
    }

    orig_openat64 = (openat_fn) fake_dlsym(libc, "openat64");
    if (!orig_openat64) {
        orig_openat64 = (openat_fn) fake_dlsym(libc, "openat");
    }

    void *libanogs = fake_dlopen("libanogs_4.7.so", RTLD_NOW);
    if (libanogs) {
        void **got_entry = (void**) fake_dlsym(libanogs, "openat64");
        if (!got_entry) got_entry = (void**) fake_dlsym(libanogs, "__openat");
        if (got_entry) {
            *got_entry = (void*) hook_openat64;
            ALOGD("[%s] GOT hook installed for openat64 in libanogs", NTAG);
        }
        fake_dlclose(libanogs);
    }
    fake_dlclose(libc);
}
