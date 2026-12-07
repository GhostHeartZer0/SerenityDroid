#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <android/log.h>
#include <jni.h>
#include <string>
#include <vector>
#include <thread>
#include <unistd.h>
#include <unordered_map>
#include <mutex>
#include <atomic>
#include <fstream>
#include <algorithm>
#include <cstring>
#include <sched.h>
#include <ctime>
#include "llama.cpp/include/llama.h"
#include "llama.cpp/ggml/include/ggml-backend.h"
#include "mtmd.h"
#include "mtmd-helper.h"

#define TAG "LlamaAndroid"

#define ANDROID_LOG_DEBUG(msg) __android_log_print(ANDROID_LOG_DEBUG, TAG, "%s", msg)
#define ANDROID_LOG_INFO(msg)  __android_log_print(ANDROID_LOG_INFO,  TAG, "%s", msg)
#define ANDROID_LOG_ERROR(msg) __android_log_print(ANDROID_LOG_ERROR, TAG, "%s", msg)

static struct llama_model *g_model = nullptr;
static struct llama_context *g_ctx = nullptr;
static struct llama_sampler *g_sampler = nullptr;
static mtmd_context *g_mtmd_ctx = nullptr;
static std::string g_last_error;
static bool g_is_done = false;
static std::atomic<bool> g_cancel_requested{false};
static bool g_backend_initialized = false;
static bool g_last_accel_state = false;
static int  g_requested_gpu_layers = 0;
static std::string g_last_backend_name = "CPU";
static std::vector<llama_token> g_last_tokens;
static std::mutex g_mutex;

static void unload_model_internal() {
    if (g_mtmd_ctx != nullptr) {
        mtmd_free(g_mtmd_ctx);
        g_mtmd_ctx = nullptr;
    }
    if (g_sampler != nullptr) {
        llama_sampler_free(g_sampler);
        g_sampler = nullptr;
    }
    if (g_ctx != nullptr) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    if (g_model != nullptr) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    g_last_tokens.clear();
    g_requested_gpu_layers = 0;
    g_is_done = true;
}

static void pin_to_perf_cores() {
    int num_cores = (int)sysconf(_SC_NPROCESSORS_CONF);
    if (num_cores <= 0) num_cores = (int)std::thread::hardware_concurrency();
    if (num_cores <= 0) return;

    std::vector<long> max_freqs(num_cores, 0);
    long highest_freq = 0;

    for (int i = 0; i < num_cores; ++i) {
        std::string path = "/sys/devices/system/cpu/cpu" + std::to_string(i) + "/cpufreq/cpuinfo_max_freq";
        std::ifstream file(path);
        if (file.is_open()) {
            long freq = 0;
            file >> freq;
            max_freqs[i] = freq;
            if (freq > highest_freq) highest_freq = freq;
        }
    }

    cpu_set_t cpuset;
    CPU_ZERO(&cpuset);
    int pinned_count = 0;

    if (highest_freq > 0) {
        long threshold = (long)(highest_freq * 0.85f);
        for (int i = 0; i < num_cores; ++i) {
            if (max_freqs[i] >= threshold) {
                CPU_SET(i, &cpuset);
                pinned_count++;
            }
        }
    }

    // Fallback: If sysfs unreadable, pin to top half of cores
    if (pinned_count == 0) {
        int start_core = std::max(0, num_cores / 2);
        for (int i = start_core; i < num_cores; ++i) {
            CPU_SET(i, &cpuset);
        }
    }

    sched_setaffinity(0, sizeof(cpu_set_t), &cpuset);
}

static void llama_android_log_callback(ggml_log_level level, const char * text, void * user_data) {
    (void) user_data;
    if (!text || text[0] == '\0') return;
    int android_level = ANDROID_LOG_INFO;
    if (level == GGML_LOG_LEVEL_WARN) android_level = ANDROID_LOG_WARN;
    else if (level == GGML_LOG_LEVEL_ERROR) android_level = ANDROID_LOG_ERROR;
    else if (level == GGML_LOG_LEVEL_DEBUG) android_level = ANDROID_LOG_DEBUG;
    __android_log_print(android_level, "LlamaNative", "%s", text);
}

// Queries ggml_backend runtime device registry instead of blindly trusting compile flags or hints.
static std::string probe_active_accelerator_device() {
    size_t dev_count = ggml_backend_dev_count();
    std::string gpu_desc;
    std::string accel_desc;

    for (size_t i = 0; i < dev_count; ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (!dev) continue;
        enum ggml_backend_dev_type dtype = ggml_backend_dev_type(dev);
        const char *name = ggml_backend_dev_name(dev);
        const char *desc = ggml_backend_dev_description(dev);
        std::string label = name ? name : "Unknown";
        if (desc && desc[0] != '\0' && label != desc) {
            label += " (";
            label += desc;
            label += ")";
        }

        if (dtype == GGML_BACKEND_DEVICE_TYPE_GPU && gpu_desc.empty()) {
            gpu_desc = label;
        } else if (dtype == GGML_BACKEND_DEVICE_TYPE_ACCEL && accel_desc.empty()) {
            accel_desc = label;
        }
    }

    if (g_last_backend_name == "HTP" && !accel_desc.empty()) {
        return accel_desc;
    }
    if (!gpu_desc.empty()) {
        return gpu_desc;
    }
    if (!accel_desc.empty()) {
        return accel_desc;
    }
    return "";
}

extern "C" {

JNIEXPORT jint JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_loadModel(
        JNIEnv *env,
        jobject /* this */,
        jstring model_path_jni,
        jint n_gpu_layers,
        jint n_context,
        jint n_threads,
        jstring mmproj_path_jni,
        jint kv_quant_k,
        jint kv_quant_v,
        jint flash_attn,
        jstring backend_hint_jni
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_model != nullptr) {
        ANDROID_LOG_DEBUG("Model already loaded, unloading first to release resources...");
        unload_model_internal();
    }

    const char *backend_hint = backend_hint_jni ? env->GetStringUTFChars(backend_hint_jni, nullptr) : nullptr;
    bool use_accel = (backend_hint && n_gpu_layers > 0 &&
                     (strcmp(backend_hint, "OpenCL") == 0 ||
                      strcmp(backend_hint, "HTP") == 0 ||
                      strcmp(backend_hint, "Vulkan") == 0));

    llama_log_set(llama_android_log_callback, nullptr);

    std::string current_hint = (backend_hint && n_gpu_layers > 0) ? backend_hint : "CPU";
    if (g_backend_initialized && (use_accel != g_last_accel_state || current_hint != g_last_backend_name)) {
        ANDROID_LOG_DEBUG("Hardware backend mode changed, deinitializing for clean state...");
        llama_backend_free();
        g_backend_initialized = false;
    }

    if (!g_backend_initialized) {
        try {
            ANDROID_LOG_INFO((std::string("Initializing llama.cpp backend mode: ") + current_hint).c_str());
            llama_backend_init();
            g_backend_initialized = true;
            g_last_accel_state = use_accel;
            g_last_backend_name = current_hint;
        } catch (const std::exception& e) {
            ANDROID_LOG_ERROR((std::string("CRITICAL: llama_backend_init failed: ") + e.what()).c_str());
            if (use_accel) {
                llama_backend_init();
                g_backend_initialized = true;
                g_last_accel_state = false;
                g_last_backend_name = "CPU";
            } else {
                if (backend_hint) env->ReleaseStringUTFChars(backend_hint_jni, backend_hint);
                return -2;
            }
        }
    }

    std::string active_dev = use_accel ? probe_active_accelerator_device() : "";
    int effective_gpu_layers = (use_accel && !active_dev.empty()) ? (int)n_gpu_layers : 0;
    if (use_accel && active_dev.empty()) {
        ANDROID_LOG_INFO((std::string("Requested ") + current_hint + " acceleration, but no GPU/accelerator device registered in ggml. Falling back to CPU.").c_str());
        g_last_accel_state = false;
    }
    g_requested_gpu_layers = effective_gpu_layers;

    pin_to_perf_cores();

    struct llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = effective_gpu_layers;
    mparams.load_mode = LLAMA_LOAD_MODE_MMAP;
    mparams.check_tensors = false;

    const char *model_path = env->GetStringUTFChars(model_path_jni, nullptr);
    g_model = llama_model_load_from_file(model_path, mparams);

    if (g_model == nullptr) {
        ANDROID_LOG_ERROR((std::string("Failed to load model from path: ") + model_path).c_str());
        env->ReleaseStringUTFChars(model_path_jni, model_path);
        if (backend_hint) env->ReleaseStringUTFChars(backend_hint_jni, backend_hint);
        return -1;
    }
    env->ReleaseStringUTFChars(model_path_jni, model_path);

    if (mmproj_path_jni != nullptr) {
        const char *mmproj_path = env->GetStringUTFChars(mmproj_path_jni, nullptr);
        env->ReleaseStringUTFChars(mmproj_path_jni, mmproj_path);
    }

    int hw_threads = (int)std::thread::hardware_concurrency();
    int default_threads = (hw_threads > 0) ? std::max(2, hw_threads / 2) : 4;
    struct llama_context_params lparams = llama_context_default_params();
    lparams.n_threads = n_threads > 0 ? n_threads : default_threads;
    lparams.n_threads_batch = lparams.n_threads;
    lparams.n_ctx = (uint32_t)n_context;
    lparams.n_batch = 512;
    lparams.type_k = (enum ggml_type)kv_quant_k;
    lparams.type_v = (enum ggml_type)kv_quant_v;
    lparams.flash_attn_type = (enum llama_flash_attn_type)flash_attn;

    g_ctx = llama_init_from_model(g_model, lparams);

    if (backend_hint) env->ReleaseStringUTFChars(backend_hint_jni, backend_hint);

    if (g_ctx == nullptr) {
        ANDROID_LOG_ERROR("Failed to create context from model");
        llama_model_free(g_model);
        g_model = nullptr;
        return -1;
    }

    g_last_tokens.clear();
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_loadMmproj(
        JNIEnv *env,
        jobject /* this */,
        jstring mmproj_path_jni,
        jboolean use_gpu
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model) {
        g_last_error = "Main LLM model must be loaded before loading mmproj projector.";
        return -1;
    }
    if (g_mtmd_ctx != nullptr) {
        mtmd_free(g_mtmd_ctx);
        g_mtmd_ctx = nullptr;
    }
    const char *mmproj_path = env->GetStringUTFChars(mmproj_path_jni, nullptr);
    mtmd_context_params mparams = mtmd_context_params_default();
    mparams.use_gpu = (bool)use_gpu;
    mparams.n_threads = std::max(2, (int)std::thread::hardware_concurrency() / 2);

    g_mtmd_ctx = mtmd_init_from_file(mmproj_path, g_model, mparams);
    if (!g_mtmd_ctx && mparams.use_gpu) {
        ANDROID_LOG_INFO("mtmd_init_from_file failed with GPU enabled. Retrying with CPU fallback (use_gpu = false)...");
        mparams.use_gpu = false;
        g_mtmd_ctx = mtmd_init_from_file(mmproj_path, g_model, mparams);
    }
    env->ReleaseStringUTFChars(mmproj_path_jni, mmproj_path);

    if (!g_mtmd_ctx) {
        g_last_error = "mtmd_init_from_file failed for: " + std::string(mmproj_path);
        ANDROID_LOG_ERROR(g_last_error.c_str());
        return -1;
    }
    g_last_error.clear();
    ANDROID_LOG_INFO("Successfully loaded mmproj vision/multimodal projector.");
    return 0;
}

JNIEXPORT void JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_unloadMmproj(
        JNIEnv *env,
        jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_mtmd_ctx != nullptr) {
        mtmd_free(g_mtmd_ctx);
        g_mtmd_ctx = nullptr;
    }
}

JNIEXPORT jboolean JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_isMultimodalLoaded(
        JNIEnv *env,
        jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return (jboolean)(g_mtmd_ctx != nullptr);
}

JNIEXPORT jboolean JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_supportsAudio(
        JNIEnv *env,
        jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return (jboolean)(g_mtmd_ctx != nullptr && mtmd_support_audio(g_mtmd_ctx));
}

JNIEXPORT jstring JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_getLastError(
        JNIEnv *env,
        jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return env->NewStringUTF(g_last_error.c_str());
}

JNIEXPORT jint JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_completion_1init_1multimodal(
        JNIEnv *env,
        jobject /* this */,
        jstring prompt_jni,
        jobjectArray media_buffers_jni,
        jfloat temp,
        jint top_k,
        jfloat top_p,
        jfloat min_p,
        jfloat penalty_repeat,
        jfloat penalty_freq,
        jfloat penalty_present
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_cancel_requested = false;
    if (!g_model || !g_ctx || !g_mtmd_ctx) {
        g_last_error = "Model or mtmd context is missing.";
        g_is_done = true;
        return -1;
    }

    if (g_sampler != nullptr) {
        llama_sampler_free(g_sampler);
        g_sampler = nullptr;
    }

    const char *prompt = env->GetStringUTFChars(prompt_jni, nullptr);
    jsize num_buffers = media_buffers_jni ? env->GetArrayLength(media_buffers_jni) : 0;

    std::vector<mtmd_bitmap*> bitmaps;
    for (jsize i = 0; i < num_buffers; ++i) {
        auto byte_array = (jbyteArray)env->GetObjectArrayElement(media_buffers_jni, i);
        if (!byte_array) continue;

        jsize len = env->GetArrayLength(byte_array);
        jbyte *buf = env->GetByteArrayElements(byte_array, nullptr);

        mtmd_helper_bitmap_wrapper wrapper = mtmd_helper_bitmap_init_from_buf(g_mtmd_ctx, (const uint8_t*)buf, (size_t)len, false);
        env->ReleaseByteArrayElements(byte_array, buf, JNI_ABORT);
        env->DeleteLocalRef(byte_array);

        if (wrapper.bitmap) {
            bitmaps.push_back(wrapper.bitmap);
        }
    }

    mtmd_input_text text;
    text.text = prompt;
    text.text_len = strlen(prompt);
    text.add_special = true;
    text.parse_special = true;

    mtmd_input_chunks *chunks = mtmd_input_chunks_init();
    std::vector<const mtmd_bitmap*> bitmap_ptrs;
    for (auto bmp : bitmaps) {
        if (bmp) bitmap_ptrs.push_back(bmp);
    }

    int32_t tok_res = mtmd_tokenize(g_mtmd_ctx, chunks, &text, bitmap_ptrs.empty() ? nullptr : bitmap_ptrs.data(), bitmap_ptrs.size());
    env->ReleaseStringUTFChars(prompt_jni, prompt);

    for (auto bmp : bitmaps) {
        mtmd_bitmap_free(bmp);
    }

    if (tok_res != 0 || !chunks) {
        if (chunks) mtmd_input_chunks_free(chunks);
        g_last_error = "Multimodal tokenization failed (code " + std::to_string(tok_res) + "). Verify image/mmproj compatibility.";
        ANDROID_LOG_ERROR(g_last_error.c_str());
        g_is_done = true;
        return -1;
    }

    // Clear KV cache for clean multimodal evaluation
    llama_memory_clear(llama_get_memory(g_ctx), true);
    g_last_tokens.clear();

    auto sparams = llama_sampler_chain_default_params();
    g_sampler = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(g_sampler, llama_sampler_init_top_k(top_k));
    llama_sampler_chain_add(g_sampler, llama_sampler_init_top_p(top_p, 1));
    llama_sampler_chain_add(g_sampler, llama_sampler_init_min_p(min_p, 1));
    llama_sampler_chain_add(g_sampler, llama_sampler_init_temp(temp));
    llama_sampler_chain_add(g_sampler, llama_sampler_init_penalties(512, penalty_repeat, penalty_freq, penalty_present));

    uint32_t seed = (temp > 0.0f) ? (uint32_t)time(NULL) : LLAMA_DEFAULT_SEED;
    llama_sampler_chain_add(g_sampler, llama_sampler_init_dist(seed));

    llama_pos new_n_past = 0;
    int eval_res = mtmd_helper_eval_chunks(g_mtmd_ctx, g_ctx, chunks, 0, 0, 512, true, &new_n_past);
    mtmd_input_chunks_free(chunks);

    if (eval_res != 0) {
        uint32_t n_ctx = llama_n_ctx(g_ctx);
        g_last_error = "Context full — image + prompt exceeded context limit (" + std::to_string(n_ctx) + " tokens). Increase KV Cache Size in Settings.";
        ANDROID_LOG_ERROR(g_last_error.c_str());
        g_is_done = true;
        return -1;
    }

    g_is_done = false;
    g_last_error.clear();
    return 0;
}

JNIEXPORT void JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_unloadModel(
        JNIEnv *env,
        jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    ANDROID_LOG_DEBUG("Unloading model and freeing resources...");
    unload_model_internal();
}

JNIEXPORT void JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_clearKvCache(
        JNIEnv *env,
        jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_last_tokens.clear();
    if (g_ctx != nullptr) {
        llama_memory_clear(llama_get_memory(g_ctx), true);
    }
}

JNIEXPORT void JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_deinitBackend(
        JNIEnv *env,
        jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    llama_backend_free();
    g_backend_initialized = false;
}

JNIEXPORT jboolean JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_isModelLoaded(
        JNIEnv *env,
        jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return (jboolean)(g_model != nullptr && g_ctx != nullptr);
}

JNIEXPORT jint JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_getModelContextLength(
        JNIEnv *env,
        jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_ctx) {
        return (jint)llama_n_ctx(g_ctx);
    }
    return 0;
}

JNIEXPORT void JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_cancelGeneration(
        JNIEnv *env,
        jobject /* this */
) {
    g_cancel_requested = true;
    g_is_done = true;
}

JNIEXPORT jstring JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_applyChatTemplate(
        JNIEnv *env,
        jobject /* this */,
        jobjectArray roles_jni,
        jobjectArray contents_jni,
        jboolean add_assistant
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || !roles_jni || !contents_jni) {
        return env->NewStringUTF("");
    }

    const char *tmpl = llama_model_chat_template(g_model, nullptr);
    if (!tmpl || tmpl[0] == '\0') {
        return env->NewStringUTF("");
    }

    jsize count = env->GetArrayLength(roles_jni);
    if (count != env->GetArrayLength(contents_jni) || count == 0) {
        return env->NewStringUTF("");
    }

    std::vector<std::string> role_storage;
    std::vector<std::string> content_storage;
    role_storage.reserve(count);
    content_storage.reserve(count);

    for (jsize i = 0; i < count; ++i) {
        auto role_obj = (jstring)env->GetObjectArrayElement(roles_jni, i);
        auto content_obj = (jstring)env->GetObjectArrayElement(contents_jni, i);

        const char *r_chars = role_obj ? env->GetStringUTFChars(role_obj, nullptr) : "";
        const char *c_chars = content_obj ? env->GetStringUTFChars(content_obj, nullptr) : "";

        role_storage.emplace_back(r_chars ? r_chars : "");
        content_storage.emplace_back(c_chars ? c_chars : "");

        if (role_obj && r_chars) env->ReleaseStringUTFChars(role_obj, r_chars);
        if (content_obj && c_chars) env->ReleaseStringUTFChars(content_obj, c_chars);
        if (role_obj) env->DeleteLocalRef(role_obj);
        if (content_obj) env->DeleteLocalRef(content_obj);
    }

    std::vector<llama_chat_message> chat_msgs;
    chat_msgs.reserve(count);
    for (jsize i = 0; i < count; ++i) {
        chat_msgs.push_back({ role_storage[i].c_str(), content_storage[i].c_str() });
    }

    int32_t needed = llama_chat_apply_template(
        tmpl,
        chat_msgs.data(),
        chat_msgs.size(),
        (bool)add_assistant,
        nullptr,
        0
    );
    if (needed <= 0) {
        return env->NewStringUTF("");
    }

    std::vector<char> out_buf((size_t)needed + 1, '\0');
    int32_t written = llama_chat_apply_template(
        tmpl,
        chat_msgs.data(),
        chat_msgs.size(),
        (bool)add_assistant,
        out_buf.data(),
        (int32_t)out_buf.size()
    );
    if (written <= 0) {
        return env->NewStringUTF("");
    }

    std::string formatted(out_buf.data(), (size_t)written);
    return env->NewStringUTF(formatted.c_str());
}

JNIEXPORT jint JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_completion_1init(
        JNIEnv *env,
        jobject /* this */,
        jstring prompt_jni,
        jfloat temp,
        jint top_k,
        jfloat top_p,
        jfloat min_p,
        jfloat penalty_repeat,
        jfloat penalty_freq,
        jfloat penalty_present
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_cancel_requested = false;
    if (!g_model || !g_ctx) {
        g_last_error = "Model or context is not loaded.";
        g_is_done = true;
        return -1;
    }

    if (g_sampler != nullptr) {
        llama_sampler_free(g_sampler);
        g_sampler = nullptr;
    }

    const llama_vocab * vocab = llama_model_get_vocab(g_model);
    const char *prompt = env->GetStringUTFChars(prompt_jni, nullptr);
    size_t prompt_len = strlen(prompt);

    int n_prompt = -llama_tokenize(vocab, prompt, (int32_t)prompt_len, NULL, 0, true, true);
    if (n_prompt <= 0) n_prompt = 512;

    std::vector<llama_token> prompt_tokens((size_t)n_prompt);
    int n_tokens = llama_tokenize(vocab, prompt, (int32_t)prompt_len, prompt_tokens.data(), (int)prompt_tokens.size(), true, true);
    if (n_tokens < 0) n_tokens = 0;
    prompt_tokens.resize((size_t)n_tokens);

    env->ReleaseStringUTFChars(prompt_jni, prompt);

    uint32_t n_ctx = llama_n_ctx(g_ctx);
    if ((uint32_t)n_tokens > n_ctx) {
        g_last_error = "Prompt context full (" + std::to_string(n_tokens) + " > " + std::to_string(n_ctx) + " tokens). Increase KV Cache Size in Settings or clear conversation history.";
        ANDROID_LOG_ERROR(g_last_error.c_str());
        g_is_done = true;
        return -1;
    }

    auto sparams = llama_sampler_chain_default_params();
    g_sampler = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(g_sampler, llama_sampler_init_top_k(top_k));
    llama_sampler_chain_add(g_sampler, llama_sampler_init_top_p(top_p, 1));
    llama_sampler_chain_add(g_sampler, llama_sampler_init_min_p(min_p, 1));
    llama_sampler_chain_add(g_sampler, llama_sampler_init_temp(temp));
    llama_sampler_chain_add(g_sampler, llama_sampler_init_penalties(512, penalty_repeat, penalty_freq, penalty_present));

    uint32_t seed = (temp > 0.0f) ? (uint32_t)time(NULL) : LLAMA_DEFAULT_SEED;
    llama_sampler_chain_add(g_sampler, llama_sampler_init_dist(seed));

    if (!prompt_tokens.empty()) {
        size_t common_prefix = 0;
        size_t max_prefix = std::min(g_last_tokens.size(), prompt_tokens.size());
        while (common_prefix < max_prefix && g_last_tokens[common_prefix] == prompt_tokens[common_prefix]) {
            common_prefix++;
        }

        if (common_prefix == prompt_tokens.size() && common_prefix > 0) {
            common_prefix = prompt_tokens.size() - 1;
        }

        if (common_prefix > 0) {
            llama_memory_seq_rm(llama_get_memory(g_ctx), 0, (int32_t)common_prefix, -1);
        } else {
            llama_memory_clear(llama_get_memory(g_ctx), true);
        }

        g_last_tokens = prompt_tokens;

        size_t start_idx = common_prefix;
        size_t batch_size = 512;

        for (size_t i = start_idx; i < prompt_tokens.size(); i += batch_size) {
            if (g_cancel_requested) {
                g_last_tokens.clear();
                g_is_done = true;
                g_last_error = "Generation cancelled.";
                return -1;
            }
            size_t current_chunk = std::min(batch_size, prompt_tokens.size() - i);
            llama_batch batch = llama_batch_get_one(&prompt_tokens[i], (int32_t)current_chunk);
            if (llama_decode(g_ctx, batch) != 0) {
                g_last_error = "llama_decode failed during prompt prefill.";
                ANDROID_LOG_ERROR(g_last_error.c_str());
                g_last_tokens.clear();
                g_is_done = true;
                return -1;
            }
        }
    }
    g_is_done = false;
    g_last_error.clear();
    return 0;
}

JNIEXPORT jstring JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_completion_1loop(
        JNIEnv *env,
        jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_cancel_requested || g_is_done || !g_model || !g_ctx || !g_sampler) {
        return env->NewStringUTF("[EOS]");
    }

    const llama_vocab * vocab = llama_model_get_vocab(g_model);
    llama_token new_token_id = llama_sampler_sample(g_sampler, g_ctx, -1);

    if (llama_vocab_is_eog(vocab, new_token_id)) {
        g_is_done = true;
        return env->NewStringUTF("[EOS]");
    }

    char buf[256];
    int n = llama_token_to_piece(vocab, new_token_id, buf, sizeof(buf), 0, true);
    std::string token_str;
    if (n > 0) {
        if (n <= (int)sizeof(buf)) {
            token_str = std::string(buf, n);
        } else {
            std::vector<char> large_buf((size_t)n);
            llama_token_to_piece(vocab, new_token_id, large_buf.data(), n, 0, true);
            token_str = std::string(large_buf.data(), (size_t)n);
        }
    }

    std::string lower_token = token_str;
    std::transform(lower_token.begin(), lower_token.end(), lower_token.begin(), ::tolower);
    if (lower_token.find("<end_of_turn>") != std::string::npos ||
        lower_token.find("<start_of_turn>") != std::string::npos ||
        lower_token.find("<turn|>") != std::string::npos ||
        lower_token.find("</s>") != std::string::npos ||
        lower_token.find("<|eot_id|>") != std::string::npos ||
        lower_token.find("<|eom_id|>") != std::string::npos ||
        lower_token.find("<|im_end|>") != std::string::npos) {
        g_is_done = true;
        return env->NewStringUTF("[EOS]");
    }

    llama_batch batch = llama_batch_get_one(&new_token_id, 1);
    if (llama_decode(g_ctx, batch) != 0) {
        g_is_done = true;
    } else {
        g_last_tokens.push_back(new_token_id);
    }

    return env->NewStringUTF(token_str.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_getBackendName(
        JNIEnv *env,
        jobject /* this */
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model) return env->NewStringUTF("NOT LOADED");

    if (g_last_accel_state && g_requested_gpu_layers > 0) {
        std::string active_dev = probe_active_accelerator_device();
        if (!active_dev.empty()) {
            std::string desc = "llama.cpp (" + active_dev + ", " + std::to_string(g_requested_gpu_layers) + "L)";
            return env->NewStringUTF(desc.c_str());
        }
        return env->NewStringUTF("llama.cpp (CPU - No GPU/Accel Device)");
    }

    return env->NewStringUTF("llama.cpp (CPU)");
}

JNIEXPORT void JNICALL
Java_com_example_serenitydroid_jni_LlamaAndroid_setThreadAffinity(
        JNIEnv * /* env */,
        jobject /* this */
) {
    pin_to_perf_cores();
}

} // extern "C"
