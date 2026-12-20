



#include <IO.h>
#include "UnixFileSystemHook.h"
#import "JniHook/JniHook.h"
#include "BaseHook.h"
#include <cstdlib>
#include <cstring>


HOOK_JNI(jstring, canonicalize0, JNIEnv *env, jobject obj, jstring path) {
    jstring redirect = IO::redirectPath(env, path);
    jstring canonical = orig_canonicalize0(env, obj, redirect);
    if (canonical == nullptr) {
        return canonical;
    }
    // Canonical answers keep the logical directory shape.
    const char *chars = env->GetStringUTFChars(canonical, nullptr);
    const char *logical = IO::unredirectPath(chars);
    jstring result = canonical;
    if (logical != chars) {
        result = env->NewStringUTF(logical);
        free(const_cast<char *>(logical));
    }
    env->ReleaseStringUTFChars(canonical, chars);
    return result;
}


HOOK_JNI(jint, getBooleanAttributes0, JNIEnv *env, jobject obj, jstring abspath) {
    jstring redirect = IO::redirectPath(env, abspath);
    return orig_getBooleanAttributes0(env, obj, redirect);
}


HOOK_JNI(jlong, getLastModifiedTime0, JNIEnv *env, jobject obj, jobject path) {
    jobject redirect = IO::redirectPath(env, path);
    return orig_getLastModifiedTime0(env, obj, redirect);
}


HOOK_JNI(jboolean, setPermission0, JNIEnv *env, jobject obj, jobject file, jint access,
         jboolean enable, jboolean owneronly) {
    jobject redirect = IO::redirectPath(env, file);
    return orig_setPermission0(env, obj, redirect, access, enable, owneronly);
}


HOOK_JNI(jboolean, createFileExclusively0, JNIEnv *env, jobject obj, jstring path) {
    jstring redirect = IO::redirectPath(env, path);
    return orig_createFileExclusively0(env, obj, redirect);
}


HOOK_JNI(jobjectArray, list0, JNIEnv *env, jobject obj, jobject file) {
    jobject redirect = IO::redirectPath(env, file);
    return orig_list0(env, obj, redirect);
}


HOOK_JNI(jboolean, createDirectory0, JNIEnv *env, jobject obj, jobject path) {
    jobject redirect = IO::redirectPath(env, path);
    return orig_createDirectory0(env, obj, redirect);
}


HOOK_JNI(jboolean, setLastModifiedTime0, JNIEnv *env, jobject obj, jobject file, jobject time) {
    jobject redirect = IO::redirectPath(env, file);
    return orig_setLastModifiedTime0(env, obj, redirect, time);
}


HOOK_JNI(jboolean, setReadOnly0, JNIEnv *env, jobject obj, jobject file) {
    jobject redirect = IO::redirectPath(env, file);
    return orig_setReadOnly0(env, obj, redirect);
}


HOOK_JNI(jboolean, checkAccess0, JNIEnv *env, jobject obj, jobject file, jint access) {
    jobject redirect = IO::redirectPath(env, file);
    return orig_checkAccess0(env, obj, redirect, access);
}


HOOK_JNI(jboolean, delete0, JNIEnv *env, jobject obj, jobject file) {
    jobject redirect = IO::redirectPath(env, file);
    return orig_delete0(env, obj, redirect);
}


HOOK_JNI(jboolean, rename0, JNIEnv *env, jobject obj, jobject from, jobject to) {
    jobject redirectFrom = IO::redirectPath(env, from);
    jobject redirectTo = IO::redirectPath(env, to);
    return orig_rename0(env, obj, redirectFrom, redirectTo);
}


HOOK_JNI(jlong, getSpace0, JNIEnv *env, jobject obj, jobject file, jint t) {
    jobject redirect = IO::redirectPath(env, file);
    return orig_getSpace0(env, obj, redirect, t);
}

// Database files are opened below the Java layer with the path string
// the guest supplied; rewrite that one entry point to the real path.
HOOK_JNI(jlong, nativeOpen, JNIEnv *env, jclass clazz, jstring path, jint flags,
         jstring label, jboolean enableTrace, jboolean enableProfile,
         jint lookasideSlotSize, jint lookasideSlotCount) {
    jstring redirect = IO::redirectPath(env, path);
    return orig_nativeOpen(env, clazz, redirect, flags, label, enableTrace, enableProfile,
                           lookasideSlotSize, lookasideSlotCount);
}

// ZipFile opens its archive in native code, bypassing the file system
// hooks above; redirect the archive path the same way.
HOOK_JNI(jlong, zipOpen, JNIEnv *env, jclass clazz, jstring name, jint mode,
         jlong lastModified, jboolean usemmap) {
    jstring redirect = IO::redirectPath(env, name);
    return orig_zipOpen(env, clazz, redirect, mode, lastModified, usemmap);
}


// java.nio.file reaches the filesystem through
// sun.nio.fs.UnixNativeDispatcher, whose native entry points take a
// raw pointer to the path bytes. That path never passes the
// java.io or libcore Os answers above, so a logical guest path
// would be opened literally. Rewrite the pointer argument to the
// real space path for every path-taking entry point, and map
// realpath/readlink answers back to the logical shape.
namespace {

struct NioPath {
    const char *original;
    const char *redirected;

    explicit NioPath(jlong path)
            : original(reinterpret_cast<const char *>(path)),
              redirected(original == nullptr
                                 ? nullptr
                                 : IO::redirectPath(original)) {
    }

    ~NioPath() {
        if (redirected != original) {
            free(const_cast<char *>(redirected));
        }
    }

    NioPath(const NioPath &) = delete;
    NioPath &operator=(const NioPath &) = delete;

    jlong get() const {
        return reinterpret_cast<jlong>(redirected);
    }
};

jbyteArray unredirectBytes(JNIEnv *env, jbyteArray bytes) {
    if (bytes == nullptr) {
        return bytes;
    }
    jsize length = env->GetArrayLength(bytes);
    char *copy = (char *) malloc(length + 1);
    env->GetByteArrayRegion(bytes, 0, length,
                            reinterpret_cast<jbyte *>(copy));
    copy[length] = '\0';
    const char *logical = IO::unredirectPath(copy);
    jbyteArray result = bytes;
    if (logical != copy) {
        jsize logicalLength = (jsize) strlen(logical);
        result = env->NewByteArray(logicalLength);
        if (result != nullptr) {
            env->SetByteArrayRegion(
                    result, 0, logicalLength,
                    reinterpret_cast<const jbyte *>(logical));
        }
        free(const_cast<char *>(logical));
    }
    free(copy);
    return result;
}

}  // namespace

HOOK_JNI(void, nio_access0, JNIEnv *env, jclass clazz, jlong path, jint mode) {
    NioPath redirect(path);
    orig_nio_access0(env, clazz, redirect.get(), mode);
}

HOOK_JNI(void, nio_chmod0, JNIEnv *env, jclass clazz, jlong path, jint mode) {
    NioPath redirect(path);
    orig_nio_chmod0(env, clazz, redirect.get(), mode);
}

HOOK_JNI(void, nio_chown0, JNIEnv *env, jclass clazz, jlong path, jint uid,
         jint gid) {
    NioPath redirect(path);
    orig_nio_chown0(env, clazz, redirect.get(), uid, gid);
}

HOOK_JNI(void, nio_lchown0, JNIEnv *env, jclass clazz, jlong path, jint uid,
         jint gid) {
    NioPath redirect(path);
    orig_nio_lchown0(env, clazz, redirect.get(), uid, gid);
}

HOOK_JNI(jlong, nio_fopen0, JNIEnv *env, jclass clazz, jlong path,
         jlong mode) {
    NioPath redirect(path);
    return orig_nio_fopen0(env, clazz, redirect.get(), mode);
}

HOOK_JNI(void, nio_fstatat0, JNIEnv *env, jclass clazz, jint dirfd, jlong path,
         jint flags, jobject attrs) {
    NioPath redirect(path);
    orig_nio_fstatat0(env, clazz, dirfd, redirect.get(), flags, attrs);
}

HOOK_JNI(void, nio_link0, JNIEnv *env, jclass clazz, jlong existing,
         jlong link) {
    NioPath redirectExisting(existing);
    NioPath redirectLink(link);
    orig_nio_link0(env, clazz, redirectExisting.get(), redirectLink.get());
}

HOOK_JNI(void, nio_lstat0, JNIEnv *env, jclass clazz, jlong path,
         jobject attrs) {
    NioPath redirect(path);
    orig_nio_lstat0(env, clazz, redirect.get(), attrs);
}

HOOK_JNI(void, nio_stat0, JNIEnv *env, jclass clazz, jlong path,
         jobject attrs) {
    NioPath redirect(path);
    orig_nio_stat0(env, clazz, redirect.get(), attrs);
}

HOOK_JNI(void, nio_statvfs0, JNIEnv *env, jclass clazz, jlong path,
         jobject attrs) {
    NioPath redirect(path);
    orig_nio_statvfs0(env, clazz, redirect.get(), attrs);
}

HOOK_JNI(void, nio_mkdir0, JNIEnv *env, jclass clazz, jlong path, jint mode) {
    NioPath redirect(path);
    orig_nio_mkdir0(env, clazz, redirect.get(), mode);
}

HOOK_JNI(void, nio_mknod0, JNIEnv *env, jclass clazz, jlong path, jint mode,
         jlong dev) {
    NioPath redirect(path);
    orig_nio_mknod0(env, clazz, redirect.get(), mode, dev);
}

HOOK_JNI(jint, nio_open0, JNIEnv *env, jclass clazz, jlong path, jint flags,
         jint mode) {
    NioPath redirect(path);
    return orig_nio_open0(env, clazz, redirect.get(), flags, mode);
}

HOOK_JNI(jint, nio_openat0, JNIEnv *env, jclass clazz, jint dirfd, jlong path,
         jint flags, jint mode) {
    NioPath redirect(path);
    return orig_nio_openat0(env, clazz, dirfd, redirect.get(), flags, mode);
}

HOOK_JNI(jlong, nio_opendir0, JNIEnv *env, jclass clazz, jlong path) {
    NioPath redirect(path);
    return orig_nio_opendir0(env, clazz, redirect.get());
}

HOOK_JNI(jlong, nio_pathconf0, JNIEnv *env, jclass clazz, jlong path,
         jint name) {
    NioPath redirect(path);
    return orig_nio_pathconf0(env, clazz, redirect.get(), name);
}

HOOK_JNI(jbyteArray, nio_readlink0, JNIEnv *env, jclass clazz, jlong path) {
    NioPath redirect(path);
    return unredirectBytes(env, orig_nio_readlink0(env, clazz,
                                                   redirect.get()));
}

HOOK_JNI(jbyteArray, nio_realpath0, JNIEnv *env, jclass clazz, jlong path) {
    NioPath redirect(path);
    return unredirectBytes(env, orig_nio_realpath0(env, clazz,
                                                   redirect.get()));
}

HOOK_JNI(void, nio_rename0, JNIEnv *env, jclass clazz, jlong from, jlong to) {
    NioPath redirectFrom(from);
    NioPath redirectTo(to);
    orig_nio_rename0(env, clazz, redirectFrom.get(), redirectTo.get());
}

HOOK_JNI(void, nio_renameat0, JNIEnv *env, jclass clazz, jint fromDirfd,
         jlong from, jint toDirfd, jlong to) {
    NioPath redirectFrom(from);
    NioPath redirectTo(to);
    orig_nio_renameat0(env, clazz, fromDirfd, redirectFrom.get(), toDirfd,
                       redirectTo.get());
}

HOOK_JNI(void, nio_rmdir0, JNIEnv *env, jclass clazz, jlong path) {
    NioPath redirect(path);
    orig_nio_rmdir0(env, clazz, redirect.get());
}

HOOK_JNI(void, nio_symlink0, JNIEnv *env, jclass clazz, jlong target,
         jlong link) {
    // An absolute logical target is stored in its real shape so the
    // kernel resolves it inside the space; readlink answers map it
    // back to the logical shape above.
    NioPath redirectTarget(target);
    NioPath redirectLink(link);
    orig_nio_symlink0(env, clazz, redirectTarget.get(), redirectLink.get());
}

HOOK_JNI(void, nio_unlink0, JNIEnv *env, jclass clazz, jlong path) {
    NioPath redirect(path);
    orig_nio_unlink0(env, clazz, redirect.get());
}

HOOK_JNI(void, nio_unlinkat0, JNIEnv *env, jclass clazz, jint dirfd,
         jlong path, jint flags) {
    NioPath redirect(path);
    orig_nio_unlinkat0(env, clazz, dirfd, redirect.get(), flags);
}

HOOK_JNI(void, nio_utimes0, JNIEnv *env, jclass clazz, jlong path,
         jlong atime, jlong mtime) {
    NioPath redirect(path);
    orig_nio_utimes0(env, clazz, redirect.get(), atime, mtime);
}

void UnixFileSystemHook::init(JNIEnv *env) {
    const char *className = "java/io/UnixFileSystem";

    try {
        JniHook::HookJniFun(env, "android/database/sqlite/SQLiteConnection", "nativeOpen",
                            "(Ljava/lang/String;ILjava/lang/String;ZZII)J",
                            (void *) new_nativeOpen, (void **) (&orig_nativeOpen), true);
        ALOGD("UnixFileSystemHook: database open path answer %s",
              orig_nativeOpen != nullptr ? "ready" : "unavailable");
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook database open, continuing without it");
    }

    try {
        JniHook::HookJniFun(env, "java/util/zip/ZipFile", "open",
                            "(Ljava/lang/String;IJZ)J",
                            (void *) new_zipOpen, (void **) (&orig_zipOpen), true);
        ALOGD("UnixFileSystemHook: zip open path answer %s",
              orig_zipOpen != nullptr ? "ready" : "unavailable");
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook zip open, continuing without it");
    }

    try {
        JniHook::HookJniFun(env, className, "canonicalize0", "(Ljava/lang/String;)Ljava/lang/String;",
                            (void *) new_canonicalize0, (void **) (&orig_canonicalize0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook canonicalize0, continuing without it");
    }
    



    
    
    try {
        JniHook::HookJniFun(env, className, "getBooleanAttributes0", "(Ljava/lang/String;)I",
                            (void *) new_getBooleanAttributes0,
                            (void **) (&orig_getBooleanAttributes0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook getBooleanAttributes0, continuing without it");
    }

    try {
        JniHook::HookJniFun(env, className, "getLastModifiedTime0", "(Ljava/io/File;)J",
                            (void *) new_getLastModifiedTime0, (void **) (&orig_getLastModifiedTime0),
                            false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook getLastModifiedTime0, continuing without it");
    }
    
    try {
        JniHook::HookJniFun(env, className, "setPermission0", "(Ljava/io/File;IZZ)Z",
                            (void *) new_setPermission0, (void **) (&orig_setPermission0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook setPermission0, continuing without it");
    }
    
    try {
        JniHook::HookJniFun(env, className, "createFileExclusively0", "(Ljava/lang/String;)Z",
                            (void *) new_createFileExclusively0,
                            (void **) (&orig_createFileExclusively0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook createFileExclusively0, continuing without it");
    }
    
    try {
        JniHook::HookJniFun(env, className, "list0", "(Ljava/io/File;)[Ljava/lang/String;",
                            (void *) new_list0, (void **) (&orig_list0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook list0, continuing without it");
    }
    
    try {
        JniHook::HookJniFun(env, className, "createDirectory0", "(Ljava/io/File;)Z",
                            (void *) new_createDirectory0, (void **) (&orig_createDirectory0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook createDirectory0, continuing without it");
    }
    
    try {
        JniHook::HookJniFun(env, className, "setLastModifiedTime0", "(Ljava/io/File;J)Z",
                            (void *) new_setLastModifiedTime0, (void **) (&orig_setLastModifiedTime0),
                            false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook setLastModifiedTime0, continuing without it");
    }
    
    try {
        JniHook::HookJniFun(env, className, "setReadOnly0", "(Ljava/io/File;)Z",
                            (void *) new_setReadOnly0, (void **) (&orig_setReadOnly0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook setReadOnly0, continuing without it");
    }
    
    try {
        JniHook::HookJniFun(env, className, "checkAccess0", "(Ljava/io/File;I)Z",
                            (void *) new_checkAccess0, (void **) (&orig_checkAccess0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook checkAccess0, continuing without it");
    }

    try {
        JniHook::HookJniFun(env, className, "delete0", "(Ljava/io/File;)Z",
                            (void *) new_delete0, (void **) (&orig_delete0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook delete0, continuing without it");
    }

    try {
        JniHook::HookJniFun(env, className, "rename0", "(Ljava/io/File;Ljava/io/File;)Z",
                            (void *) new_rename0, (void **) (&orig_rename0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook rename0, continuing without it");
    }

    try {
        JniHook::HookJniFun(env, className, "getSpace0", "(Ljava/io/File;I)J",
                            (void *) new_getSpace0, (void **) (&orig_getSpace0), false);
    } catch (...) {
        ALOGD("UnixFileSystemHook: Failed to hook getSpace0, continuing without it");
    }

    {
        struct NioHook {
            const char *name;
            const char *sign;
            void *newFun;
            void **origFun;
        };
        const char *nioClass = "sun/nio/fs/UnixNativeDispatcher";
        NioHook nioHooks[] = {
                {"access0", "(JI)V", (void *) new_nio_access0,
                 (void **) &orig_nio_access0},
                {"chmod0", "(JI)V", (void *) new_nio_chmod0,
                 (void **) &orig_nio_chmod0},
                {"chown0", "(JII)V", (void *) new_nio_chown0,
                 (void **) &orig_nio_chown0},
                {"lchown0", "(JII)V", (void *) new_nio_lchown0,
                 (void **) &orig_nio_lchown0},
                {"fopen0", "(JJ)J", (void *) new_nio_fopen0,
                 (void **) &orig_nio_fopen0},
                {"fstatat0",
                 "(IJILsun/nio/fs/UnixFileAttributes;)V",
                 (void *) new_nio_fstatat0,
                 (void **) &orig_nio_fstatat0},
                {"link0", "(JJ)V", (void *) new_nio_link0,
                 (void **) &orig_nio_link0},
                {"lstat0", "(JLsun/nio/fs/UnixFileAttributes;)V",
                 (void *) new_nio_lstat0, (void **) &orig_nio_lstat0},
                {"stat0", "(JLsun/nio/fs/UnixFileAttributes;)V",
                 (void *) new_nio_stat0, (void **) &orig_nio_stat0},
                {"statvfs0", "(JLsun/nio/fs/UnixFileStoreAttributes;)V",
                 (void *) new_nio_statvfs0,
                 (void **) &orig_nio_statvfs0},
                {"mkdir0", "(JI)V", (void *) new_nio_mkdir0,
                 (void **) &orig_nio_mkdir0},
                {"mknod0", "(JIJ)V", (void *) new_nio_mknod0,
                 (void **) &orig_nio_mknod0},
                {"open0", "(JII)I", (void *) new_nio_open0,
                 (void **) &orig_nio_open0},
                {"openat0", "(IJII)I", (void *) new_nio_openat0,
                 (void **) &orig_nio_openat0},
                {"opendir0", "(J)J", (void *) new_nio_opendir0,
                 (void **) &orig_nio_opendir0},
                {"pathconf0", "(JI)J", (void *) new_nio_pathconf0,
                 (void **) &orig_nio_pathconf0},
                {"readlink0", "(J)[B", (void *) new_nio_readlink0,
                 (void **) &orig_nio_readlink0},
                {"realpath0", "(J)[B", (void *) new_nio_realpath0,
                 (void **) &orig_nio_realpath0},
                {"rename0", "(JJ)V", (void *) new_nio_rename0,
                 (void **) &orig_nio_rename0},
                {"renameat0", "(IJIJ)V", (void *) new_nio_renameat0,
                 (void **) &orig_nio_renameat0},
                {"rmdir0", "(J)V", (void *) new_nio_rmdir0,
                 (void **) &orig_nio_rmdir0},
                {"symlink0", "(JJ)V", (void *) new_nio_symlink0,
                 (void **) &orig_nio_symlink0},
                {"unlink0", "(J)V", (void *) new_nio_unlink0,
                 (void **) &orig_nio_unlink0},
                {"unlinkat0", "(IJI)V", (void *) new_nio_unlinkat0,
                 (void **) &orig_nio_unlinkat0},
                {"utimes0", "(JJJ)V", (void *) new_nio_utimes0,
                 (void **) &orig_nio_utimes0},
        };
        // Boot-class native entries resolve lazily: before first use
        // the method slot holds the runtime lookup stub, and calling
        // that stub directly from native code crashes. Call each
        // entry once with harmless arguments first so the slot holds
        // the real implementation when it is captured below.
        {
            jclass nioClazz = env->FindClass(nioClass);
            if (nioClazz != nullptr) {
                static const char warmPath[] = "/dev/null";
                static const char warmMode[] = "r";
                for (auto &hook : nioHooks) {
                    jmethodID mid = env->GetStaticMethodID(
                            nioClazz, hook.name, hook.sign);
                    if (mid == nullptr) {
                        env->ExceptionClear();
                        continue;
                    }
                    jvalue args[4] = {};
                    int argCount = 0;
                    const char *sig = hook.sign + 1;
                    bool first = true;
                    while (*sig != ')' && *sig != '\0' && argCount < 4) {
                        if (*sig == 'J') {
                            bool modeArg = strcmp(hook.name, "fopen0") == 0
                                           && !first;
                            bool timeArg = strcmp(hook.name, "utimes0") == 0
                                           && !first;
                            args[argCount].j = timeArg ? -1
                                    : reinterpret_cast<jlong>(
                                            modeArg ? warmMode : warmPath);
                            sig++;
                        } else if (*sig == 'I') {
                            args[argCount].i = first ? -100 : 0;
                            sig++;
                        } else if (*sig == 'L') {
                            const char *end = strchr(sig, ';');
                            char className[96] = {};
                            size_t len = end != nullptr
                                    ? (size_t) (end - sig - 1) : 0;
                            if (len >= sizeof(className)) {
                                len = sizeof(className) - 1;
                            }
                            memcpy(className, sig + 1, len);
                            jclass attrsClass = env->FindClass(className);
                            jobject attrs = nullptr;
                            if (attrsClass != nullptr) {
                                jmethodID ctor = env->GetMethodID(
                                        attrsClass, "<init>", "()V");
                                if (ctor != nullptr) {
                                    attrs = env->NewObject(attrsClass, ctor);
                                }
                            }
                            if (env->ExceptionCheck()) {
                                env->ExceptionClear();
                            }
                            args[argCount].l = attrs;
                            sig = end != nullptr ? end + 1 : sig + 1;
                        } else {
                            sig++;
                            continue;
                        }
                        argCount++;
                        first = false;
                    }
                    const char *ret = strchr(hook.sign, ')');
                    char retType = ret != nullptr ? ret[1] : 'V';
                    if (retType == 'J') {
                        env->CallStaticLongMethodA(nioClazz, mid, args);
                    } else if (retType == 'I') {
                        env->CallStaticIntMethodA(nioClazz, mid, args);
                    } else if (retType == '[' || retType == 'L') {
                        env->CallStaticObjectMethodA(nioClazz, mid, args);
                    } else {
                        env->CallStaticVoidMethodA(nioClazz, mid, args);
                    }
                    if (env->ExceptionCheck()) {
                        env->ExceptionClear();
                    }
                }
            } else {
                env->ExceptionClear();
            }
        }
        int ready = 0;
        for (auto &hook : nioHooks) {
            try {
                JniHook::HookJniFun(env, nioClass, hook.name, hook.sign,
                                    hook.newFun, hook.origFun, true);
            } catch (...) {
            }
            if (*hook.origFun != nullptr) {
                ready++;
            }
        }
        int distinct = 0;
        for (auto &hook : nioHooks) {
            bool seen = false;
            for (auto &other : nioHooks) {
                if (&other == &hook) break;
                if (*other.origFun == *hook.origFun) seen = true;
            }
            if (!seen && *hook.origFun != nullptr) distinct++;
        }
        ALOGD("UnixFileSystemHook: nio path answers ready %d/%d distinct %d",
              ready, (int) (sizeof(nioHooks) / sizeof(nioHooks[0])),
              distinct);
    }
}
