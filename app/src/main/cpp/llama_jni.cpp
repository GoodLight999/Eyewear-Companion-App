// PLaMo 3 Translate を llama.cpp で動かすための最小の JNI 層。
// 翻訳は temperature 0（貪欲法）、停止タグで打ち切り。
#include <jni.h>
#include <atomic>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"

#ifdef __ANDROID__
#include <android/log.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "EyewearLlama", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "EyewearLlama", __VA_ARGS__)
#else
#include <cstdio>
#define LOGI(...) do { fprintf(stderr, __VA_ARGS__); fputc('\n', stderr); } while (0)
#define LOGE(...) do { fprintf(stderr, __VA_ARGS__); fputc('\n', stderr); } while (0)
#endif

namespace {

struct Engine {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    llama_sampler *sampler = nullptr;
    const llama_vocab *vocab = nullptr;
    std::mutex mu;
    std::atomic<bool> cancel{false};
};

std::once_flag g_backend_once;

std::string jstr(JNIEnv *env, jstring s) {
    if (!s) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

// JNI の NewStringUTF は「修正 UTF-8」しか受けないので、UTF-16 に直して渡す。
jstring to_jstring(JNIEnv *env, const std::string &s) {
    std::u16string u;
    u.reserve(s.size());
    size_t i = 0;
    while (i < s.size()) {
        unsigned char c = static_cast<unsigned char>(s[i]);
        uint32_t cp;
        size_t n;
        if (c < 0x80) { cp = c; n = 1; }
        else if ((c >> 5) == 0x6) { cp = c & 0x1F; n = 2; }
        else if ((c >> 4) == 0xE) { cp = c & 0x0F; n = 3; }
        else if ((c >> 3) == 0x1E) { cp = c & 0x07; n = 4; }
        else { i++; continue; }
        if (i + n > s.size()) break;  // 途中で切れた文字は捨てる
        bool ok = true;
        for (size_t k = 1; k < n; k++) {
            unsigned char cc = static_cast<unsigned char>(s[i + k]);
            if ((cc >> 6) != 0x2) { ok = false; break; }
            cp = (cp << 6) | (cc & 0x3F);
        }
        if (!ok) { i++; continue; }
        i += n;
        if (cp >= 0x10000) {
            cp -= 0x10000;
            u.push_back(static_cast<char16_t>(0xD800 + (cp >> 10)));
            u.push_back(static_cast<char16_t>(0xDC00 + (cp & 0x3FF)));
        } else {
            u.push_back(static_cast<char16_t>(cp));
        }
    }
    return env->NewString(reinterpret_cast<const jchar *>(u.data()), static_cast<jsize>(u.size()));
}

std::string piece(const llama_vocab *vocab, llama_token t) {
    char buf[256];
    int n = llama_token_to_piece(vocab, t, buf, sizeof(buf), 0, true);
    if (n < 0) {
        std::string big(static_cast<size_t>(-n), '\0');
        n = llama_token_to_piece(vocab, t, big.data(), static_cast<int32_t>(big.size()), 0, true);
        return n > 0 ? big.substr(0, static_cast<size_t>(n)) : std::string();
    }
    return std::string(buf, static_cast<size_t>(n));
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_io_github_goodlight999_eyewear_translate_LlamaNative_nativeLoad(
        JNIEnv *env, jclass, jstring jpath, jint nThreads, jint nCtx) {
    std::call_once(g_backend_once, [] { llama_backend_init(); });
    std::string path = jstr(env, jpath);

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;  // CPU のみ（電力と安定性を優先）
    llama_model *model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) {
        LOGE("model load failed: %s", path.c_str());
        return 0;
    }

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = static_cast<uint32_t>(nCtx);
    cp.n_batch = static_cast<uint32_t>(nCtx);
    cp.n_ubatch = 512;
    cp.n_threads = nThreads;
    cp.n_threads_batch = nThreads;
    llama_context *ctx = llama_init_from_model(model, cp);
    if (!ctx) {
        LOGE("context init failed");
        llama_model_free(model);
        return 0;
    }

    auto sparams = llama_sampler_chain_default_params();
    llama_sampler *smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl, llama_sampler_init_greedy());

    auto *e = new Engine();
    e->model = model;
    e->ctx = ctx;
    e->sampler = smpl;
    e->vocab = llama_model_get_vocab(model);
    LOGI("loaded %s (ctx=%d threads=%d)", path.c_str(), nCtx, nThreads);
    return reinterpret_cast<jlong>(e);
}

JNIEXPORT jstring JNICALL
Java_io_github_goodlight999_eyewear_translate_LlamaNative_nativeGenerate(
        JNIEnv *env, jclass, jlong handle, jstring jprompt, jint maxTokens) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (!e) return to_jstring(env, "");
    std::lock_guard<std::mutex> lock(e->mu);
    e->cancel = false;

    std::string prompt = jstr(env, jprompt);
    // 毎回プロンプト全体を渡す方式（履歴もプロンプトに含める）なので、前回の KV を捨てる
    llama_memory_clear(llama_get_memory(e->ctx), true);
    llama_sampler_reset(e->sampler);

    const int n_ctx = static_cast<int>(llama_n_ctx(e->ctx));
    std::vector<llama_token> tokens(prompt.size() + 16);
    int n = llama_tokenize(e->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
                           tokens.data(), static_cast<int32_t>(tokens.size()), true, true);
    if (n < 0) {
        tokens.resize(static_cast<size_t>(-n));
        n = llama_tokenize(e->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
                           tokens.data(), static_cast<int32_t>(tokens.size()), true, true);
    }
    if (n <= 0) return to_jstring(env, "");
    tokens.resize(static_cast<size_t>(n));
    if (n + maxTokens > n_ctx) {
        LOGE("prompt too long: %d tokens (ctx %d)", n, n_ctx);
        return to_jstring(env, "");
    }

    llama_batch batch = llama_batch_get_one(tokens.data(), n);
    if (llama_decode(e->ctx, batch) != 0) {
        LOGE("decode(prompt) failed");
        return to_jstring(env, "");
    }

    std::string out;
    static const char *kStops[] = {"<|plamo:tag|>", "<|plamo:bos|>"};
    for (int i = 0; i < maxTokens && !e->cancel; i++) {
        llama_token t = llama_sampler_sample(e->sampler, e->ctx, -1);
        if (llama_vocab_is_eog(e->vocab, t)) break;
        out += piece(e->vocab, t);
        bool stop = false;
        for (const char *s : kStops) {
            size_t p = out.find(s);
            if (p != std::string::npos) { out.resize(p); stop = true; break; }
        }
        if (stop) break;
        llama_token next = t;
        llama_batch b = llama_batch_get_one(&next, 1);
        if (llama_decode(e->ctx, b) != 0) {
            LOGE("decode(token) failed");
            break;
        }
    }
    return to_jstring(env, out);
}

JNIEXPORT void JNICALL
Java_io_github_goodlight999_eyewear_translate_LlamaNative_nativeCancel(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (e) e->cancel = true;
}

JNIEXPORT void JNICALL
Java_io_github_goodlight999_eyewear_translate_LlamaNative_nativeFree(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (!e) return;
    e->cancel = true;
    {
        std::lock_guard<std::mutex> lock(e->mu);
        if (e->sampler) llama_sampler_free(e->sampler);
        if (e->ctx) llama_free(e->ctx);
        if (e->model) llama_model_free(e->model);
    }
    delete e;
}

}  // extern "C"
