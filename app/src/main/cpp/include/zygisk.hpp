// Minimal zygisk.hpp stub for compilation
// Replace with official header from Magisk source:
// https://github.com/topjohnwu/Magisk/blob/master/native/jni/zygisk/zygisk.hpp

#pragma once

#include <jni.h>
#include <string>

namespace zygisk {

    enum class State : int {
        POST_ZYGOTE_FORK = 0,
        POST_APP_FORK = 1,
    };

    struct Api {
        virtual void hookJniNative(JNIEnv *env, const char *className,
                                   const char *methodName, const char *signature,
                                   void *hookFunc, void **origFunc) = 0;
        virtual void *findNativePtr(JNIEnv *env, const char *className,
                                    const char *methodName, const char *signature) = 0;
        virtual void forbidUnload() = 0;
        virtual void setOption(int opt) = 0;
    };

    struct ModuleBase {
        virtual void onLoad(Api *api, JNIEnv *env) = 0;
        virtual void preAppSpecialize(Api *api, JNIEnv *env, jstring processName) = 0;
        virtual void postAppSpecialize(Api *api, JNIEnv *env, jstring processName) = 0;
        virtual void preServerSpecialize(Api *api, JNIEnv *env, jstring processName) = 0;
        virtual void postServerSpecialize(Api *api, JNIEnv *env, jstring processName) = 0;
    };

#define REGISTER_ZYGISK_MODULE(className)                  \
    extern "C" zygisk::ModuleBase *zygisk_module_entry() { \
        return new className();                            \
    }

} // namespace zygisk
