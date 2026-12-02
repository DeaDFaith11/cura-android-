// JNI bridge around CuraEngine's command-line front end.
// CuraEngine is AGPLv3; see vendor/curaengine-4.13.2/LICENSE.

#include <jni.h>
#include <android/log.h>

#include <cerrno>
#include <exception>
#include <fcntl.h>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

#include "Application.h"

namespace
{
constexpr const char* kTag = "CuraEngine";

JavaVM* g_vm = nullptr;
jclass g_callback_class = nullptr;
jmethodID g_on_progress = nullptr;
jmethodID g_on_stage = nullptr;

void notifyJava(bool progress, float value, const char* stage)
{
    if (g_vm == nullptr || g_callback_class == nullptr) return;
    JNIEnv* env = nullptr;
    bool attached = false;
    if (g_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        if (g_vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
        attached = true;
    }
    if (progress && g_on_progress != nullptr) {
        env->CallStaticVoidMethod(g_callback_class, g_on_progress, value);
    } else if (!progress && g_on_stage != nullptr && stage != nullptr) {
        jstring text = env->NewStringUTF(stage);
        env->CallStaticVoidMethod(g_callback_class, g_on_stage, text);
        env->DeleteLocalRef(text);
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (attached) g_vm->DetachCurrentThread();
}

std::string toString(JNIEnv* env, jstring value)
{
    if (value == nullptr) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}
}

extern "C" void cura_android_progress(float progress)
{
    notifyJava(true, progress, nullptr);
}

extern "C" void cura_android_stage(const char* name)
{
    notifyJava(false, 0.0f, name);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_curaandroid_CuraNative_slice(
        JNIEnv* env,
        jclass clazz,
        jstring jStlPath,
        jstring jDefinitionsPath,
        jstring jExtruderPath,
        jstring jOutputPath,
        jobjectArray jSettings)
{
    env->GetJavaVM(&g_vm);
    if (g_callback_class == nullptr) {
        g_callback_class = static_cast<jclass>(env->NewGlobalRef(clazz));
        g_on_progress = env->GetStaticMethodID(g_callback_class, "onProgress", "(F)V");
        g_on_stage = env->GetStaticMethodID(g_callback_class, "onStage", "(Ljava/lang/String;)V");
        if (g_on_progress == nullptr || g_on_stage == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, kTag, "Progress callbacks not found");
        }
    }

    std::vector<std::string> args;
    args.emplace_back("CuraEngine");
    args.emplace_back("slice");

    const std::string definitions = toString(env, jDefinitionsPath);
    const std::string extruder = toString(env, jExtruderPath);
    const std::string stl = toString(env, jStlPath);
    const std::string output = toString(env, jOutputPath);

    if (definitions.empty() || extruder.empty() || stl.empty() || output.empty()) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Empty path argument");
        return JNI_FALSE;
    }

    args.emplace_back("-j");
    args.emplace_back(definitions);
    args.emplace_back("-j");
    args.emplace_back(extruder);
    args.emplace_back("-s");
    args.emplace_back("machine_extruder_count=1");

    if (jSettings != nullptr) {
        const jsize count = env->GetArrayLength(jSettings);
        for (jsize i = 0; i < count; ++i) {
            auto setting = static_cast<jstring>(env->GetObjectArrayElement(jSettings, i));
            const std::string text = toString(env, setting);
            env->DeleteLocalRef(setting);
            if (!text.empty()) {
                args.emplace_back("-s");
                args.emplace_back(text);
            }
        }
    }

    args.emplace_back("-l");
    args.emplace_back(stl);
    args.emplace_back("-o");
    args.emplace_back(output);

    std::vector<char*> argv;
    argv.reserve(args.size());
    for (std::string& arg : args) argv.push_back(arg.data());

    // CuraEngine's ofstream cannot create a brand-new file inside the app data
    // directory on some devices, so make sure the output exists first.
    int out_fd = open(output.c_str(), O_CREAT | O_WRONLY | O_TRUNC, 0600);
    if (out_fd >= 0) close(out_fd);
    else __android_log_print(ANDROID_LOG_ERROR, kTag, "Cannot create output file %s (errno %d)", output.c_str(), errno);

    __android_log_print(ANDROID_LOG_INFO, kTag, "Starting slice of %s", stl.c_str());
    try {
        cura::Application::getInstance().run(argv.size(), argv.data());
    } catch (const std::exception& error) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Slice failed: %s", error.what());
        return JNI_FALSE;
    } catch (...) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Slice failed with unknown exception");
        return JNI_FALSE;
    }
    cura_android_progress(1.0f);
    struct stat st{};
    if (stat(output.c_str(), &st) == 0)
        __android_log_print(ANDROID_LOG_INFO, kTag, "Slice finished -> %s (%ld bytes)", output.c_str(), (long)st.st_size);
    else
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Engine returned but output missing: %s (errno %d)", output.c_str(), errno);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_curaandroid_CuraNative_engineVersion(JNIEnv* env, jclass)
{
    return env->NewStringUTF("CuraEngine 4.13.2 (Android build)");
}
