// JNI bridge around CuraEngine's command-line front end.
// CuraEngine is AGPLv3; see vendor/curaengine-4.13.2/LICENSE.

#include <jni.h>
#include <android/log.h>

#include <exception>
#include <string>
#include <vector>

#include "Application.h"

namespace
{
constexpr const char* kTag = "CuraEngine";

std::string toString(JNIEnv* env, jstring value)
{
    if (value == nullptr)
    {
        return {};
    }
    const char* chars = env->GetStringUTFChars(value, nullptr);
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_curaandroid_CuraNative_slice(
        JNIEnv* env,
        jclass,
        jstring jStlPath,
        jstring jDefinitionsPath,
        jstring jExtruderPath,
        jstring jOutputPath,
        jobjectArray jSettings)
{
    std::vector<std::string> args;
    args.emplace_back("CuraEngine");
    args.emplace_back("slice");

    const std::string definitions = toString(env, jDefinitionsPath);
    const std::string extruder = toString(env, jExtruderPath);
    const std::string stl = toString(env, jStlPath);
    const std::string output = toString(env, jOutputPath);

    if (definitions.empty() || extruder.empty() || stl.empty() || output.empty())
    {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Empty path argument");
        return JNI_FALSE;
    }

    args.emplace_back("-j");
    args.emplace_back(definitions);
    args.emplace_back("-j");
    args.emplace_back(extruder);
    args.emplace_back("-s");
    args.emplace_back("machine_extruder_count=1");

    if (jSettings != nullptr)
    {
        const jsize count = env->GetArrayLength(jSettings);
        for (jsize i = 0; i < count; ++i)
        {
            auto setting = static_cast<jstring>(env->GetObjectArrayElement(jSettings, i));
            const std::string text = toString(env, setting);
            env->DeleteLocalRef(setting);
            if (!text.empty())
            {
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
    for (std::string& arg : args)
    {
        argv.push_back(arg.data());
    }

    __android_log_print(ANDROID_LOG_INFO, kTag, "Starting slice of %s", stl.c_str());
    try
    {
        cura::Application::getInstance().run(argv.size(), argv.data());
    }
    catch (const std::exception& error)
    {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Slice failed: %s", error.what());
        return JNI_FALSE;
    }
    catch (...)
    {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Slice failed with unknown exception");
        return JNI_FALSE;
    }
    __android_log_print(ANDROID_LOG_INFO, kTag, "Slice finished -> %s", output.c_str());
    return JNI_TRUE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_curaandroid_CuraNative_engineVersion(JNIEnv* env, jclass)
{
    return env->NewStringUTF("CuraEngine 4.13.2 (Android build)");
}
