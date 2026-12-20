



#include "IO.h"
#include "Log.h"
#include <cstdlib>
#include <cstring>
#include <cstdarg>
#include <cstdio>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
#include "Dobby/dobby.h"
#include "xdl.h"

jmethodID getAbsolutePathMethodId;

list<IO::RelocateInfo> relocate_rule;
list<const char *> black_rule;

char *replace(const char *str, const char *src, const char *dst) {
    const char *pos = str;
    int count = 0;
    while ((pos = strstr(pos, src))) {
        count++;
        pos += strlen(src);
    }

    size_t result_len = strlen(str) + (strlen(dst) - strlen(src)) * count + 1;
    char *result = (char *) malloc(result_len);
    memset(result, 0, result_len);

    const char *left = str;
    const char *right = nullptr;

    while ((right = strstr(left, src))) {
        strncat(result, left, right - left);
        strcat(result, dst);
        right += strlen(src);
        left = right;
    }
    strcat(result, left);
    return result;
}

static bool prefixMatch(const char *path, const char *prefix) {
    size_t len = strlen(prefix);
    return strncmp(path, prefix, len) == 0 && (path[len] == '\0' || path[len] == '/');
}

// Replace only the matched prefix; returns a malloc'd string.
static const char *splicePrefix(const char *path, const char *from,
                                const char *to) {
    size_t fromLen = strlen(from);
    size_t toLen = strlen(to);
    size_t restLen = strlen(path) - fromLen;
    char *result = (char *) malloc(toLen + restLen + 1);
    memcpy(result, to, toLen);
    memcpy(result + toLen, path + fromLen, restLen + 1);
    return result;
}

const char *IO::redirectPath(const char *__path) {
    if (__path == nullptr || strstr(__path, "/blackbox/")) {
        return __path;
    }
    for (auto &black : black_rule) {
        if (prefixMatch(__path, black)) {
            return __path;
        }
    }
    // Longest matching rule wins, so a specific rule (for example a
    // library directory) beats the broader data-directory rule
    // regardless of registration order.
    const RelocateInfo *best = nullptr;
    size_t bestLen = 0;
    for (auto &info : relocate_rule) {
        size_t len = strlen(info.targetPath);
        if (len > bestLen && prefixMatch(__path, info.targetPath)) {
            best = &info;
            bestLen = len;
        }
    }
    if (best == nullptr) {
        return __path;
    }
    return splicePrefix(__path, best->targetPath, best->relocatePath);
}

const char *IO::unredirectPath(const char *__path) {
    if (__path == nullptr) {
        return __path;
    }
    const RelocateInfo *best = nullptr;
    size_t bestLen = 0;
    for (auto &info : relocate_rule) {
        size_t len = strlen(info.relocatePath);
        if (len > bestLen && prefixMatch(__path, info.relocatePath)) {
            best = &info;
            bestLen = len;
        }
    }
    if (best == nullptr) {
        return __path;
    }
    return splicePrefix(__path, best->relocatePath, best->targetPath);
}

void IO::addBlackRule(const char *path) {
    black_rule.push_back(path);
}

jstring IO::redirectPath(JNIEnv *env, jstring path) {




    return BoxCore::redirectPathString(env, path);
}

jobject IO::redirectPath(JNIEnv *env, jobject path) {






    return BoxCore::redirectPathFile(env, path);
}

void IO::addRule(const char *targetPath, const char *relocatePath) {
    IO::RelocateInfo info{};
    info.targetPath = targetPath;
    info.relocatePath = relocatePath;
    relocate_rule.push_back(info);
}

// Native file entry points: asset loading and other framework
// native code open package files through libc directly, below
// every Java entry. Redirect those opens with the same rules
// Java file access uses.
static int (*orig_open)(const char *, int, ...) = nullptr;
static int (*orig_openat)(int, const char *, int, ...) = nullptr;
static FILE *(*orig_fopen)(const char *, const char *) = nullptr;
static int (*orig_access)(const char *, int) = nullptr;
static int (*orig_stat)(const char *, struct stat *) = nullptr;
static int (*orig_lstat)(const char *, struct stat *) = nullptr;

static const char *redirected(const char *path, bool *changed) {
    const char *result = IO::redirectPath(path);
    *changed = result != path;
    return result;
}

static int my_open(const char *path, int flags, ...) {
    mode_t mode = 0;
    if (flags & (O_CREAT | O_TMPFILE)) {
        va_list args;
        va_start(args, flags);
        mode = va_arg(args, mode_t);
        va_end(args);
    }
    bool changed = false;
    const char *target = redirected(path, &changed);
    int fd = orig_open(target, flags, mode);
    if (changed) free((void *) target);
    return fd;
}

static int my_openat(int dirfd, const char *path, int flags, ...) {
    mode_t mode = 0;
    if (flags & (O_CREAT | O_TMPFILE)) {
        va_list args;
        va_start(args, flags);
        mode = va_arg(args, mode_t);
        va_end(args);
    }
    bool changed = false;
    const char *target = (dirfd == AT_FDCWD || path == nullptr
            || path[0] == '/') ? redirected(path, &changed) : path;
    int fd = orig_openat(dirfd, target, flags, mode);
    if (changed) free((void *) target);
    return fd;
}

static FILE *my_fopen(const char *path, const char *mode) {
    bool changed = false;
    const char *target = redirected(path, &changed);
    FILE *file = orig_fopen(target, mode);
    if (changed) free((void *) target);
    return file;
}

static int my_access(const char *path, int mode) {
    bool changed = false;
    const char *target = redirected(path, &changed);
    int result = orig_access(target, mode);
    if (changed) free((void *) target);
    return result;
}

static int my_stat(const char *path, struct stat *buf) {
    bool changed = false;
    const char *target = redirected(path, &changed);
    int result = orig_stat(target, buf);
    if (changed) free((void *) target);
    return result;
}

static int my_lstat(const char *path, struct stat *buf) {
    bool changed = false;
    const char *target = redirected(path, &changed);
    int result = orig_lstat(target, buf);
    if (changed) free((void *) target);
    return result;
}

static void installNativeFileEntries() {
    static bool installed = false;
    if (installed) return;
    installed = true;
    void *handle = xdl_open("libc.so", XDL_DEFAULT);
    if (!handle) return;
    struct Entry {
        const char *name;
        void *replace;
        void **origin;
    };
    Entry entries[] = {
            {"open", (void *) my_open, (void **) &orig_open},
            {"open64", (void *) my_open, (void **) &orig_open},
            {"openat", (void *) my_openat, (void **) &orig_openat},
            {"openat64", (void *) my_openat, (void **) &orig_openat},
            {"fopen", (void *) my_fopen, (void **) &orig_fopen},
            {"access", (void *) my_access, (void **) &orig_access},
            {"stat", (void *) my_stat, (void **) &orig_stat},
            {"lstat", (void *) my_lstat, (void **) &orig_lstat},
    };
    int hooked = 0;
    for (auto &entry : entries) {
        void *target = xdl_sym(handle, entry.name, nullptr);
        if (target && DobbyHook(target, entry.replace,
                entry.origin) == 0) {
            hooked++;
        }
    }
    ALOGD("native file entries live=%d", hooked);
    xdl_close(handle);
}

void IO::init(JNIEnv *env) {
    jclass tmpFile = env->FindClass("java/io/File");
    getAbsolutePathMethodId = env->GetMethodID(tmpFile, "getAbsolutePath", "()Ljava/lang/String;");
    installNativeFileEntries();
}
