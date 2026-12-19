



#include <IO.h>
#include "UnixFileSystemHook.h"
#import "JniHook/JniHook.h"
#include "BaseHook.h"
#include <cstdlib>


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
}