#include <jni.h>
#include <android/log.h>
#include <whisper.h>

#include <atomic>
#include <cstdint>
#include <string>
#include <vector>

#define LOG_TAG "MoodwaveWhisper"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

struct WhisperSession {
    whisper_context * ctx = nullptr;
    std::atomic<bool> cancel{false};
};

static void progress_callback(whisper_context * /*ctx*/, whisper_state * /*state*/, int progress, void * user_data) {
    JNIEnv * env = nullptr;
    JavaVM * jvm = static_cast<JavaVM *>(user_data);
    if (jvm == nullptr) return;
    bool attached = false;
    if (jvm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) {
        if (jvm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
        attached = true;
    }
    if (env != nullptr) {
        jclass cls = env->FindClass("com/moodwave/player/audio/lyrics/WhisperEngine");
        if (cls != nullptr) {
            jmethodID mid = env->GetStaticMethodID(cls, "onNativeProgress", "(F)V");
            if (mid != nullptr) {
                float value = progress <= 0 ? 0.0f : (progress >= 100 ? 1.0f : progress / 100.0f);
                env->CallStaticVoidMethod(cls, mid, value);
                if (env->ExceptionCheck()) env->ExceptionClear();
            }
        }
    }
    if (attached) jvm->DetachCurrentThread();
}

static bool abort_callback(void * user_data) {
    auto * session = static_cast<WhisperSession *>(user_data);
    return session == nullptr || session->cancel.load();
}

// Converts UTF-8 to a Java String safely (handles BMP and surrogate pairs).
static jstring utf8ToJString(JNIEnv * env, const char * text) {
    if (text == nullptr) text = "";
    std::vector<jchar> out;
    const unsigned char * p = reinterpret_cast<const unsigned char *>(text);
    while (*p) {
        uint32_t cp = 0;
        if (*p < 0x80) {
            cp = *p++;
        } else if ((*p & 0xE0) == 0xC0) {
            cp = (*p++ & 0x1F) << 6;
            if ((*p & 0xC0) == 0x80) cp |= (*p++ & 0x3F);
        } else if ((*p & 0xF0) == 0xE0) {
            cp = (*p++ & 0x0F) << 12;
            if ((*p & 0xC0) == 0x80) cp |= (*p++ & 0x3F) << 6;
            if ((*p & 0xC0) == 0x80) cp |= (*p++ & 0x3F);
        } else if ((*p & 0xF8) == 0xF0) {
            cp = (*p++ & 0x07) << 18;
            if ((*p & 0xC0) == 0x80) cp |= (*p++ & 0x3F) << 12;
            if ((*p & 0xC0) == 0x80) cp |= (*p++ & 0x3F) << 6;
            if ((*p & 0xC0) == 0x80) cp |= (*p++ & 0x3F);
        } else {
            p++;
            continue;
        }
        if (cp <= 0xFFFF) {
            out.push_back(static_cast<jchar>(cp));
        } else {
            cp -= 0x10000;
            out.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
            out.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
        }
    }
    return env->NewString(out.empty() ? nullptr : out.data(), static_cast<jsize>(out.size()));
}

static std::string jstringToUtf8(JNIEnv * env, jstring value) {
    if (value == nullptr) return std::string();
    const char * chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return std::string();
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    return out;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_moodwave_player_audio_lyrics_WhisperEngine_nativeInit(JNIEnv * env, jobject /*thiz*/, jstring modelPath) {
    if (modelPath == nullptr) return 0L;
    const char * path = env->GetStringUTFChars(modelPath, nullptr);
    if (path == nullptr) return 0L;
    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    whisper_context * ctx = whisper_init_from_file_with_params(path, cparams);
    env->ReleaseStringUTFChars(modelPath, path);
    if (ctx == nullptr) {
        LOGE("Could not load Whisper model");
        return 0L;
    }
    auto * session = new WhisperSession();
    session->ctx = ctx;
    return reinterpret_cast<jlong>(session);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_moodwave_player_audio_lyrics_WhisperEngine_nativeTranscribe(
        JNIEnv * env, jobject /*thiz*/, jlong ptr, jfloatArray samples, jint threads,
        jstring language, jstring initialPrompt, jboolean useVad, jstring vadModelPath) {
    auto * session = reinterpret_cast<WhisperSession *>(ptr);
    if (session == nullptr || session->ctx == nullptr || samples == nullptr) return nullptr;
    session->cancel.store(false);
    jsize len = env->GetArrayLength(samples);
    if (len <= 0) {
        return env->NewObjectArray(0, env->FindClass("java/lang/String"), nullptr);
    }
    jfloat * data = env->GetFloatArrayElements(samples, nullptr);
    if (data == nullptr) return nullptr;

    std::string lang = jstringToUtf8(env, language);
    std::string prompt = jstringToUtf8(env, initialPrompt);
    std::string vadPath = jstringToUtf8(env, vadModelPath);
    if (lang.empty()) lang = "fa";

    JavaVM * jvm = nullptr;
    env->GetJavaVM(&jvm);

    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.n_threads = threads > 0 ? threads : 2;
    params.translate = false;
    // Always use the explicit language from the app; auto-detect is unreliable on singing.
    params.language = lang.c_str();
    params.detect_language = false;
    params.no_context = true;
    params.carry_initial_prompt = !prompt.empty();
    params.initial_prompt = prompt.empty() ? nullptr : prompt.c_str();
    params.single_segment = false;
    params.print_special = false;
    params.print_progress = false;
    params.print_realtime = false;
    params.print_timestamps = false;
    params.token_timestamps = false;
    params.suppress_blank = true;
    params.suppress_nst = true;
    params.temperature = 0.0f;
    params.temperature_inc = 0.2f;
    params.entropy_thold = 2.4f;
    params.logprob_thold = -1.0f;
    params.no_speech_thold = 0.6f;
    params.max_initial_ts = 1.0f;
    params.abort_callback = abort_callback;
    params.abort_callback_user_data = session;
    params.progress_callback = progress_callback;
    params.progress_callback_user_data = jvm;

    const bool vadReady = useVad == JNI_TRUE && !vadPath.empty();
    if (vadReady) {
        params.vad = true;
        params.vad_model_path = vadPath.c_str();
        whisper_vad_params vadParams = whisper_vad_default_params();
        // Singing gives lower VAD probabilities than speech. A high threshold
        // drops whole vocal lines, so only trim quiet non-vocal parts.
        vadParams.threshold = 0.10f;
        vadParams.min_speech_duration_ms = 100;
        vadParams.min_silence_duration_ms = 200;
        vadParams.speech_pad_ms = 100;
        vadParams.samples_overlap = 0.1f;
        params.vad_params = vadParams;
    } else {
        params.vad = false;
        params.vad_model_path = nullptr;
    }

    int rc = whisper_full(session->ctx, params, data, len);
    env->ReleaseFloatArrayElements(samples, data, JNI_ABORT);
    if (rc != 0 || session->cancel.load()) return nullptr;

    int n = whisper_full_n_segments(session->ctx);
    jclass stringClass = env->FindClass("java/lang/String");
    jobjectArray result = env->NewObjectArray(n > 0 ? n : 0, stringClass, nullptr);
    if (result == nullptr) return nullptr;
    for (int i = 0; i < n; ++i) {
        int64_t t0 = whisper_full_get_segment_t0(session->ctx, i) * 10; // 10ms units -> ms
        int64_t t1 = whisper_full_get_segment_t1(session->ctx, i) * 10;
        if (t0 < 0) t0 = 0;
        if (t1 < t0) t1 = t0;
        const char * raw = whisper_full_get_segment_text(session->ctx, i);
        std::string text = raw != nullptr ? raw : "";
        for (char & c : text) {
            if (c == '\n' || c == '\r' || c == '\t') c = ' ';
        }
        std::string line = std::to_string(t0) + "\t" + std::to_string(t1) + "\t" + text;
        jstring jline = utf8ToJString(env, line.c_str());
        env->SetObjectArrayElement(result, i, jline);
        env->DeleteLocalRef(jline);
    }
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_moodwave_player_audio_lyrics_WhisperEngine_nativeCancel(JNIEnv * /*env*/, jobject /*thiz*/, jlong ptr) {
    auto * session = reinterpret_cast<WhisperSession *>(ptr);
    if (session != nullptr) session->cancel.store(true);
}

extern "C" JNIEXPORT void JNICALL
Java_com_moodwave_player_audio_lyrics_WhisperEngine_nativeFree(JNIEnv * /*env*/, jobject /*thiz*/, jlong ptr) {
    auto * session = reinterpret_cast<WhisperSession *>(ptr);
    if (session == nullptr) return;
    if (session->ctx != nullptr) whisper_free(session->ctx);
    delete session;
}
