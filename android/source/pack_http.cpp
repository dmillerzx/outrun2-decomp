// Port (enhancements/pack_download.hpp): DOWNLOAD PACK's HTTPS transfers through Android's
// java.net.HttpURLConnection (system TLS certificates, zero extra native dependencies).
#include "pack_http.hpp"
#include "enhancements/pack_download.hpp"
#include <SDL_system.h>
#include <jni.h>
#include <cstdint>
#include <string>
#include <vector>

namespace outrun::android_runtime {
namespace {

JavaVM* g_jvm = nullptr;
jclass g_activity_class = nullptr;
jmethodID g_http_get_mid = nullptr;

struct Transfer {
    const enhancements::PackHttpSink* sink{};
    bool stopped{};
};

struct JniThreadEnv {
    JNIEnv* env{};
    bool attached{};

    JniThreadEnv() {
        if (!g_jvm) return;
        const jint r = g_jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
        if (r == JNI_EDETACHED) {
            if (g_jvm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
                attached = true;
            } else {
                env = nullptr;
            }
        } else if (r != JNI_OK) {
            env = nullptr;
        }
    }
    ~JniThreadEnv() {
        if (attached && g_jvm) {
            g_jvm->DetachCurrentThread();
        }
    }
};

bool android_http_get(const std::string& url, const enhancements::PackHttpSink& sink, std::string& error) {
    if (!g_jvm || !g_activity_class || !g_http_get_mid) {
        error = "Android HTTP bridge unavailable";
        return false;
    }
    JniThreadEnv jni;
    if (!jni.env) {
        error = "JNI thread attach failed";
        return false;
    }
    JNIEnv* env = jni.env;
    jstring jurl = env->NewStringUTF(url.c_str());
    if (!jurl) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        error = "out of memory";
        return false;
    }
    Transfer t{&sink, false};
    jstring jerr = reinterpret_cast<jstring>(
        env->CallStaticObjectMethod(
            g_activity_class,
            g_http_get_mid,
            jurl,
            static_cast<jlong>(reinterpret_cast<std::intptr_t>(&t))));
    env->DeleteLocalRef(jurl);

    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        if (jerr) env->DeleteLocalRef(jerr);
        error = "HTTP JNI exception";
        return false;
    }
    if (jerr) {
        const char* chars = env->GetStringUTFChars(jerr, nullptr);
        if (chars) {
            error = chars;
            env->ReleaseStringUTFChars(jerr, chars);
        } else {
            error = "HTTP request failed";
        }
        env->DeleteLocalRef(jerr);
        return false;
    }
    if (t.stopped) {
        error = "stopped";
        return false;
    }
    return true;
}

} // namespace

void pack_http_install() {
    if (g_activity_class && g_http_get_mid) {
        enhancements::pack_download_set_http(&android_http_get);
        return;
    }
    JNIEnv* env = reinterpret_cast<JNIEnv*>(SDL_AndroidGetJNIEnv());
    jobject activity = reinterpret_cast<jobject>(SDL_AndroidGetActivity());
    if (!env || !activity) return;

    JavaVM* vm = nullptr;
    if (env->GetJavaVM(&vm) != JNI_OK || !vm) {
        env->DeleteLocalRef(activity);
        return;
    }
    jclass local_cls = env->GetObjectClass(activity);
    env->DeleteLocalRef(activity);
    if (!local_cls) return;

    jmethodID mid = env->GetStaticMethodID(local_cls, "httpGet", "(Ljava/lang/String;J)Ljava/lang/String;");
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        mid = nullptr;
    }
    if (!mid) {
        env->DeleteLocalRef(local_cls);
        return;
    }

    jclass global_cls = reinterpret_cast<jclass>(env->NewGlobalRef(local_cls));
    env->DeleteLocalRef(local_cls);
    if (!global_cls) return;

    g_jvm = vm;
    g_activity_class = global_cls;
    g_http_get_mid = mid;
    enhancements::pack_download_set_http(&android_http_get);
}

} // namespace outrun::android_runtime

extern "C" JNIEXPORT jboolean JNICALL
Java_org_outrun2_c2c_OutRunActivity_nativeHttpChunk(
    JNIEnv* env, jclass, jlong native_ctx, jbyteArray data, jint len, jlong total) {
    if (!native_ctx || !data || len < 0) return JNI_FALSE;
    if (len == 0) return JNI_TRUE;
    auto* t = reinterpret_cast<outrun::android_runtime::Transfer*>(static_cast<std::intptr_t>(native_ctx));
    const std::uint64_t total_u64 = total > 0 ? static_cast<std::uint64_t>(total) : 0ull;
    const auto size = static_cast<std::size_t>(len);
    bool keep_going = false;
    if (size <= 65536u) {
        std::uint8_t buf[65536];
        env->GetByteArrayRegion(data, 0, len, reinterpret_cast<jbyte*>(buf));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return JNI_FALSE;
        }
        keep_going = (*t->sink)(buf, size, total_u64);
    } else {
        std::vector<std::uint8_t> buf(size);
        env->GetByteArrayRegion(data, 0, len, reinterpret_cast<jbyte*>(buf.data()));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return JNI_FALSE;
        }
        keep_going = (*t->sink)(buf.data(), size, total_u64);
    }
    if (!keep_going) {
        t->stopped = true;
        return JNI_FALSE;
    }
    return JNI_TRUE;
}
