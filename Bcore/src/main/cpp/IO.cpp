



#include "IO.h"
#include "Log.h"
#include <cstdlib>
#include <cstring>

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

void IO::init(JNIEnv *env) {
    jclass tmpFile = env->FindClass("java/io/File");
    getAbsolutePathMethodId = env->GetMethodID(tmpFile, "getAbsolutePath", "()Ljava/lang/String;");
}
