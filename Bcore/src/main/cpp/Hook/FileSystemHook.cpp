#include "FileSystemHook.h"
#include "IO.h"
#include "Log.h"
#include "xdl.h"
#include "Dobby/dobby.h"
#include <sys/stat.h>
#include <sys/types.h>
#include <dirent.h>
#include <fcntl.h>
#include <stdarg.h>
#include <cstring>
#include <cstdlib>
#include <unistd.h>
#include <limits.h>

// Native file access redirection: guest directory answers use logical
// path shapes, so libc file functions map those paths back to the real
// space directories. Paths outside the redirect rules pass through
// unchanged. This covers native libraries (for example the database
// engine) that open files below the Java layer.

namespace {

struct Redirected {
    const char *path;
    bool owned;
    explicit Redirected(const char *p) : path(IO::redirectPath(p)), owned(path != p) {}
    ~Redirected() {
        if (owned) free(const_cast<char *>(path));
    }
};

int (*orig_open)(const char *, int, ...) = nullptr;
int (*orig_open64)(const char *, int, ...) = nullptr;
int (*orig_openat)(int, const char *, int, ...) = nullptr;
int (*orig_openat64)(int, const char *, int, ...) = nullptr;
int (*orig_stat)(const char *, struct stat *) = nullptr;
int (*orig_lstat)(const char *, struct stat *) = nullptr;
int (*orig_fstatat)(int, const char *, struct stat *, int) = nullptr;
int (*orig_access)(const char *, int) = nullptr;
int (*orig_faccessat)(int, const char *, int, int) = nullptr;
int (*orig_mkdir)(const char *, mode_t) = nullptr;
int (*orig_mkdirat)(int, const char *, mode_t) = nullptr;
int (*orig_unlink)(const char *) = nullptr;
int (*orig_unlinkat)(int, const char *, int) = nullptr;
int (*orig_rename)(const char *, const char *) = nullptr;
int (*orig_renameat)(int, const char *, int, const char *) = nullptr;
int (*orig_truncate)(const char *, off_t) = nullptr;
int (*orig_chmod)(const char *, mode_t) = nullptr;
int (*orig_fchmodat)(int, const char *, mode_t, int) = nullptr;
ssize_t (*orig_readlink)(const char *, char *, size_t) = nullptr;
ssize_t (*orig_readlinkat)(int, const char *, char *, size_t) = nullptr;
DIR *(*orig_opendir)(const char *) = nullptr;
char *(*orig_realpath)(const char *, char *) = nullptr;
int (*orig_utimensat)(int, const char *, const struct timespec *, int) = nullptr;
int (*orig_symlink)(const char *, const char *) = nullptr;
int (*orig_link)(const char *, const char *) = nullptr;

int new_open(const char *pathname, int flags, ...) {
    mode_t mode = 0;
    if (flags & (O_CREAT | O_TMPFILE)) {
        va_list args;
        va_start(args, flags);
        mode = va_arg(args, mode_t);
        va_end(args);
    }
    Redirected r(pathname);
    return orig_open(r.path, flags, mode);
}

int new_open64(const char *pathname, int flags, ...) {
    mode_t mode = 0;
    if (flags & (O_CREAT | O_TMPFILE)) {
        va_list args;
        va_start(args, flags);
        mode = va_arg(args, mode_t);
        va_end(args);
    }
    Redirected r(pathname);
    return orig_open64(r.path, flags, mode);
}

int new_openat(int dirfd, const char *pathname, int flags, ...) {
    mode_t mode = 0;
    if (flags & (O_CREAT | O_TMPFILE)) {
        va_list args;
        va_start(args, flags);
        mode = va_arg(args, mode_t);
        va_end(args);
    }
    if (pathname != nullptr && pathname[0] == '/') {
        Redirected r(pathname);
        return orig_openat(dirfd, r.path, flags, mode);
    }
    return orig_openat(dirfd, pathname, flags, mode);
}

int new_openat64(int dirfd, const char *pathname, int flags, ...) {
    mode_t mode = 0;
    if (flags & (O_CREAT | O_TMPFILE)) {
        va_list args;
        va_start(args, flags);
        mode = va_arg(args, mode_t);
        va_end(args);
    }
    if (pathname != nullptr && pathname[0] == '/') {
        Redirected r(pathname);
        return orig_openat64(dirfd, r.path, flags, mode);
    }
    return orig_openat64(dirfd, pathname, flags, mode);
}

int new_stat(const char *pathname, struct stat *buf) {
    Redirected r(pathname);
    return orig_stat(r.path, buf);
}

int new_lstat(const char *pathname, struct stat *buf) {
    Redirected r(pathname);
    return orig_lstat(r.path, buf);
}

int new_fstatat(int dirfd, const char *pathname, struct stat *buf, int flags) {
    if (pathname != nullptr && pathname[0] == '/') {
        Redirected r(pathname);
        return orig_fstatat(dirfd, r.path, buf, flags);
    }
    return orig_fstatat(dirfd, pathname, buf, flags);
}

int new_access(const char *pathname, int mode) {
    Redirected r(pathname);
    return orig_access(r.path, mode);
}

int new_faccessat(int dirfd, const char *pathname, int mode, int flags) {
    if (pathname != nullptr && pathname[0] == '/') {
        Redirected r(pathname);
        return orig_faccessat(dirfd, r.path, mode, flags);
    }
    return orig_faccessat(dirfd, pathname, mode, flags);
}

int new_mkdir(const char *pathname, mode_t mode) {
    Redirected r(pathname);
    return orig_mkdir(r.path, mode);
}

int new_mkdirat(int dirfd, const char *pathname, mode_t mode) {
    if (pathname != nullptr && pathname[0] == '/') {
        Redirected r(pathname);
        return orig_mkdirat(dirfd, r.path, mode);
    }
    return orig_mkdirat(dirfd, pathname, mode);
}

int new_unlink(const char *pathname) {
    Redirected r(pathname);
    return orig_unlink(r.path);
}

int new_unlinkat(int dirfd, const char *pathname, int flags) {
    if (pathname != nullptr && pathname[0] == '/') {
        Redirected r(pathname);
        return orig_unlinkat(dirfd, r.path, flags);
    }
    return orig_unlinkat(dirfd, pathname, flags);
}

int new_rename(const char *oldpath, const char *newpath) {
    Redirected ro(oldpath);
    Redirected rn(newpath);
    return orig_rename(ro.path, rn.path);
}

int new_renameat(int olddirfd, const char *oldpath, int newdirfd, const char *newpath) {
    Redirected ro(oldpath != nullptr && oldpath[0] == '/' ? oldpath : nullptr);
    Redirected rn(newpath != nullptr && newpath[0] == '/' ? newpath : nullptr);
    return orig_renameat(olddirfd, ro.path != nullptr ? ro.path : oldpath,
                         newdirfd, rn.path != nullptr ? rn.path : newpath);
}

int new_truncate(const char *pathname, off_t length) {
    Redirected r(pathname);
    return orig_truncate(r.path, length);
}

int new_chmod(const char *pathname, mode_t mode) {
    Redirected r(pathname);
    return orig_chmod(r.path, mode);
}

int new_fchmodat(int dirfd, const char *pathname, mode_t mode, int flags) {
    if (pathname != nullptr && pathname[0] == '/') {
        Redirected r(pathname);
        return orig_fchmodat(dirfd, r.path, mode, flags);
    }
    return orig_fchmodat(dirfd, pathname, mode, flags);
}

ssize_t new_readlink(const char *pathname, char *buf, size_t bufsiz) {
    Redirected r(pathname);
    return orig_readlink(r.path, buf, bufsiz);
}

ssize_t new_readlinkat(int dirfd, const char *pathname, char *buf, size_t bufsiz) {
    if (pathname != nullptr && pathname[0] == '/') {
        Redirected r(pathname);
        return orig_readlinkat(dirfd, r.path, buf, bufsiz);
    }
    return orig_readlinkat(dirfd, pathname, buf, bufsiz);
}

DIR *new_opendir(const char *pathname) {
    Redirected r(pathname);
    return orig_opendir(r.path);
}

char *new_realpath(const char *pathname, char *resolved) {
    Redirected r(pathname);
    char *result = orig_realpath(r.path, resolved);
    if (result != nullptr && r.owned) {
        // Answer in logical shape, matching the path the guest asked about.
        const char *logical = IO::unredirectPath(result);
        if (logical != result) {
            size_t len = strlen(logical);
            if (len < PATH_MAX) {
                memcpy(result, logical, len + 1);
            }
            free(const_cast<char *>(logical));
        }
    }
    return result;
}

int new_utimensat(int dirfd, const char *pathname, const struct timespec *times, int flags) {
    if (pathname != nullptr && pathname[0] == '/') {
        Redirected r(pathname);
        return orig_utimensat(dirfd, r.path, times, flags);
    }
    return orig_utimensat(dirfd, pathname, times, flags);
}

int new_symlink(const char *target, const char *linkpath) {
    Redirected r(linkpath);
    return orig_symlink(target, r.path);
}

int new_link(const char *oldpath, const char *newpath) {
    Redirected ro(oldpath);
    Redirected rn(newpath);
    return orig_link(ro.path, rn.path);
}

void *handle = nullptr;

template <typename T>
void hookOne(const char *name, void *replacement, T **original) {
    void *target = xdl_sym(handle, name, nullptr);
    if (target == nullptr) {
        ALOGD("FileSystemHook: %s not found", name);
        return;
    }
    if (DobbyHook(target, replacement, reinterpret_cast<void **>(original)) == 0) {
        ALOGD("FileSystemHook: %s ready", name);
    } else {
        ALOGE("FileSystemHook: %s failed", name);
    }
}

}  // namespace

void FileSystemHook::init() {
    static bool initialized = false;
    if (initialized) return;
    initialized = true;
    handle = xdl_open("libc.so", XDL_DEFAULT);
    if (!handle) {
        ALOGE("FileSystemHook: libc.so not found");
        return;
    }
    hookOne("open", reinterpret_cast<void *>(new_open), &orig_open);
    hookOne("open64", reinterpret_cast<void *>(new_open64), &orig_open64);
    hookOne("openat", reinterpret_cast<void *>(new_openat), &orig_openat);
    hookOne("openat64", reinterpret_cast<void *>(new_openat64), &orig_openat64);
    hookOne("stat", reinterpret_cast<void *>(new_stat), &orig_stat);
    hookOne("lstat", reinterpret_cast<void *>(new_lstat), &orig_lstat);
    hookOne("fstatat", reinterpret_cast<void *>(new_fstatat), &orig_fstatat);
    hookOne("access", reinterpret_cast<void *>(new_access), &orig_access);
    hookOne("faccessat", reinterpret_cast<void *>(new_faccessat), &orig_faccessat);
    hookOne("mkdir", reinterpret_cast<void *>(new_mkdir), &orig_mkdir);
    hookOne("mkdirat", reinterpret_cast<void *>(new_mkdirat), &orig_mkdirat);
    hookOne("unlink", reinterpret_cast<void *>(new_unlink), &orig_unlink);
    hookOne("unlinkat", reinterpret_cast<void *>(new_unlinkat), &orig_unlinkat);
    hookOne("rename", reinterpret_cast<void *>(new_rename), &orig_rename);
    hookOne("renameat", reinterpret_cast<void *>(new_renameat), &orig_renameat);
    hookOne("truncate", reinterpret_cast<void *>(new_truncate), &orig_truncate);
    hookOne("chmod", reinterpret_cast<void *>(new_chmod), &orig_chmod);
    hookOne("fchmodat", reinterpret_cast<void *>(new_fchmodat), &orig_fchmodat);
    hookOne("readlink", reinterpret_cast<void *>(new_readlink), &orig_readlink);
    hookOne("readlinkat", reinterpret_cast<void *>(new_readlinkat), &orig_readlinkat);
    hookOne("opendir", reinterpret_cast<void *>(new_opendir), &orig_opendir);
    hookOne("realpath", reinterpret_cast<void *>(new_realpath), &orig_realpath);
    hookOne("utimensat", reinterpret_cast<void *>(new_utimensat), &orig_utimensat);
    hookOne("symlink", reinterpret_cast<void *>(new_symlink), &orig_symlink);
    hookOne("link", reinterpret_cast<void *>(new_link), &orig_link);
    xdl_close(handle);
    handle = nullptr;
}
