#pragma once

#include <jni.h>
#include <string>

namespace zygisk {

    struct AppSpecializeArgs {
        jint &uid;
        jint &pid;
        jint &gid;
        jint &reference_count;
        jstring &process;
        jint &flags;
        jint &mount_external;
        jstring &se_info;
        jstring &nice_name;
        jstring &app_data_dir;
        jobjectArray &managed_properties;
        jstring &disabled_file;
    };

    struct ServerSpecializeArgs {
        jint &uid;
        jint &pid;
        jint &gid;
        jint &reference_count;
        jobjectArray &managed_properties;
    };

    class Api {
    public:
        virtual void hookJniNative(
            JNIEnv *env,
            const char *className,
            const char *methodName,
            const char *methodSig,
            void *hook,
            void **orig) = 0;

        virtual void hookMethod(
            JNIEnv *env,
            void *method,
            void *hook,
            void **orig) = 0;

        virtual void forbidUnload() = 0;
        virtual bool findClass(const char *name, JNIEnv *env, jclass *cls) = 0;
        virtual void *getNativeInterface() = 0;
        virtual ~Api() = default;
    };

    class ModuleBase {
    public:
        virtual void onLoad(Api *api, JNIEnv *env) {
            (void)api;
            (void)env;
        }
        virtual void preAppSpecialize(Api *api, JNIEnv *env, jstring processName) {
            (void)api;
            (void)env;
            (void)processName;
        }
        virtual void postAppSpecialize(Api *api, JNIEnv *env, jstring processName) {
            (void)api;
            (void)env;
            (void)processName;
        }
        virtual void preServerSpecialize(Api *api, JNIEnv *env, jstring processName) {
            (void)api;
            (void)env;
            (void)processName;
        }
        virtual void postServerSpecialize(Api *api, JNIEnv *env, jstring processName) {
            (void)api;
            (void)env;
            (void)processName;
        }
        virtual ~ModuleBase() = default;
    };

} // namespace zygisk

#define REGISTER_ZYGISK_MODULE(module)                     \
    extern "C" zygisk::ModuleBase *zygisk_module_entry() { \
        return new module();                               \
    }