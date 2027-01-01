#include <jni.h>
#include <llama.h>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <vector>
#include <algorithm>

namespace {
struct ModelDeleter { void operator()(llama_model * p) const { llama_model_free(p); } };
struct ContextDeleter { void operator()(llama_context * p) const { llama_free(p); } };
using Model = std::unique_ptr<llama_model, ModelDeleter>;
using Context = std::unique_ptr<llama_context, ContextDeleter>;

struct Engine {
    Model model;
    Context context;
    void unload() { context.reset(); model.reset(); }
    ~Engine() { unload(); }
};

void throw_java(JNIEnv * env, const char * type, const char * message) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass(type), message);
}

// llama.cpp may invoke its progress callback from a native thread.
struct Cancellation {
    JavaVM * vm;
    jobject flag;
    jmethodID get;
    bool cancelled() const {
        JNIEnv * env = nullptr;
        bool attached = vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) == JNI_EDETACHED;
        if (attached && vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return true;
        if (!env) return true;
        bool result = env->CallBooleanMethod(flag, get);
        if (env->ExceptionCheck()) { env->ExceptionClear(); result = true; }
        if (attached) vm->DetachCurrentThread();
        return result;
    }
};

bool progress(float, void * data) { return !static_cast<Cancellation *>(data)->cancelled(); }
bool abort_generation(void * data) { return static_cast<Cancellation *>(data)->cancelled(); }

struct GlobalReference {
    JNIEnv * env;
    jobject value;
    ~GlobalReference() { if (value) env->DeleteGlobalRef(value); }
};

struct RequestContext {
    llama_context * context;
    RequestContext(llama_context * ctx, Cancellation * cancellation) : context(ctx) {
        if (!llama_get_memory(context)) throw std::invalid_argument("This model cannot run text chat. Choose a decoder-only chat model.");
        llama_memory_clear(llama_get_memory(context), true);
        llama_set_abort_callback(context, abort_generation, cancellation);
    }
    ~RequestContext() {
        llama_set_abort_callback(context, nullptr, nullptr);
        llama_memory_clear(llama_get_memory(context), true);
    }
};

struct SamplerDeleter { void operator()(llama_sampler * p) const { llama_sampler_free(p); } };
struct BatchDeleter { void operator()(llama_batch_ext * p) const { llama_batch_ext_free(p); } };

void evaluate(llama_context * context, llama_batch_ext * batch, const llama_token * tokens,
              int count, int position, const Cancellation & cancellation) {
    if (cancellation.cancelled()) throw std::runtime_error("cancelled");
    llama_batch_ext_clear(batch);
    for (int i = 0; i < count; ++i) {
        const int index = llama_batch_ext_add_token(batch, 0, tokens[i]);
        const llama_pos token_position = position + i;
        if (index < 0 || !llama_batch_ext_set_pos(batch, index, &token_position)) {
            throw std::runtime_error("Could not prepare the prompt for the model.");
        }
    }
    if (!llama_batch_ext_set_output_logits(batch, count - 1, true) ||
        llama_process(context, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
        throw std::runtime_error("The model could not process this request. Try a shorter prompt.");
    }
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_loganbachman_pocketllm_inference_NativeBridge_create(JNIEnv * env, jobject) {
    try {
        static std::once_flag backend;
        std::call_once(backend, [] { llama_backend_init(); });
        return reinterpret_cast<jlong>(new Engine());
    } catch (const std::exception &) {
        throw_java(env, "java/io/IOException", "Could not initialize the model engine.");
        return 0;
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_loganbachman_pocketllm_inference_NativeBridge_load(
        JNIEnv * env, jobject, jlong handle, jstring path, jobject cancel_flag) {
    auto * engine = reinterpret_cast<Engine *>(handle);
    if (!engine) { throw_java(env, "java/lang/IllegalStateException", "The model engine is closed."); return nullptr; }
    const char * raw_path = env->GetStringUTFChars(path, nullptr);
    if (!raw_path) return nullptr;
    const std::string filename(raw_path);
    env->ReleaseStringUTFChars(path, raw_path);
    JavaVM * vm = nullptr;
    env->GetJavaVM(&vm);
    jobject flag = env->NewGlobalRef(cancel_flag);
    if (!flag) return nullptr;
    jclass flag_class = env->GetObjectClass(cancel_flag);
    jmethodID get = env->GetMethodID(flag_class, "get", "()Z");
    env->DeleteLocalRef(flag_class);
    Cancellation cancellation{vm, flag, get};
    try {
        engine->unload();
        if (cancellation.cancelled()) throw std::runtime_error("cancelled");
        auto parameters = llama_model_default_params();
        parameters.n_gpu_layers = 0;
        parameters.check_tensors = true;
        parameters.progress_callback = progress;
        parameters.progress_callback_user_data = &cancellation;
        Model model(llama_model_load_from_file(filename.c_str(), parameters));
        if (!model) throw std::runtime_error("load failed");
        if (cancellation.cancelled()) throw std::runtime_error("cancelled");
        auto context_parameters = llama_context_default_params();
        context_parameters.n_ctx = 2048;
        context_parameters.n_batch = 128;
        context_parameters.n_ubatch = 128;
        context_parameters.n_threads = 4;
        context_parameters.n_threads_batch = 4;
        Context context(llama_init_from_model(model.get(), context_parameters));
        if (!context) throw std::runtime_error("context failed");
        if (cancellation.cancelled()) throw std::runtime_error("cancelled");
        char description[256] = {};
        llama_model_desc(model.get(), description, sizeof(description));
        engine->model = std::move(model);
        engine->context = std::move(context);
        env->DeleteGlobalRef(flag);
        return env->NewStringUTF(description);
    } catch (const std::exception &) {
        const bool cancelled = cancellation.cancelled();
        env->DeleteGlobalRef(flag);
        throw_java(env, cancelled ? "java/util/concurrent/CancellationException" : "java/io/IOException",
            cancelled ? "Model loading cancelled." : "Could not load this model. It may be incomplete, unsupported, or too large for available memory.");
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_loganbachman_pocketllm_inference_NativeBridge_unload(JNIEnv *, jobject, jlong handle) {
    if (handle) reinterpret_cast<Engine *>(handle)->unload();
}

extern "C" JNIEXPORT void JNICALL
Java_com_loganbachman_pocketllm_inference_NativeBridge_destroy(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Engine *>(handle);
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_loganbachman_pocketllm_inference_NativeBridge_generate(
        JNIEnv * env, jobject, jlong handle, jbyteArray prompt_bytes, jint max_tokens, jobject cancel_flag, jobject stream) {
    auto * engine = reinterpret_cast<Engine *>(handle);
    if (!engine || !engine->model || !engine->context) {
        throw_java(env, "java/lang/IllegalStateException", "Load a model before sending a prompt.");
        return nullptr;
    }
    GlobalReference flag{env, env->NewGlobalRef(cancel_flag)};
    if (!flag.value) return nullptr;
    JavaVM * vm = nullptr;
    env->GetJavaVM(&vm);
    jclass flag_class = env->GetObjectClass(cancel_flag);
    jmethodID get = env->GetMethodID(flag_class, "get", "()Z");
    env->DeleteLocalRef(flag_class);
    Cancellation cancellation{vm, flag.value, get};
    try {
        const auto size = env->GetArrayLength(prompt_bytes);
        if (size <= 0 || size > 65536 || max_tokens < 1 || max_tokens > 256) {
            throw std::invalid_argument("Shorten the prompt and try again.");
        }
        std::string prompt(size, '\0');
        env->GetByteArrayRegion(prompt_bytes, 0, size, reinterpret_cast<jbyte *>(prompt.data()));
        if (env->ExceptionCheck()) return nullptr;
        if (prompt.find('\0') != std::string::npos) {
            throw std::invalid_argument("The prompt contains an unsupported null character.");
        }
        const char * chat_template = llama_model_chat_template(engine->model.get(), nullptr);
        if (!chat_template) throw std::invalid_argument("This model has no chat template. Choose an instruction-tuned chat model.");
        const llama_chat_message message{"user", prompt.c_str()};
        std::vector<char> formatted(prompt.size() * 2 + 1024);
        int formatted_size = llama_chat_apply_template(chat_template, &message, 1, true, formatted.data(), formatted.size());
        if (formatted_size < 0 || formatted_size > 262144) {
            throw std::invalid_argument("This model's chat template is not supported yet. Choose another chat model.");
        }
        if (formatted_size > static_cast<int>(formatted.size())) {
            formatted.resize(formatted_size);
            if (llama_chat_apply_template(chat_template, &message, 1, true, formatted.data(), formatted.size()) != formatted_size) {
                throw std::runtime_error("Could not format the prompt for this model.");
            }
        }
        const auto * vocab = llama_model_get_vocab(engine->model.get());
        const int required = llama_tokenize(vocab, formatted.data(), formatted_size, nullptr, 0, true, true);
        const int capacity = static_cast<int>(llama_n_ctx(engine->context.get())) - max_tokens;
        if (required >= 0 || required < -capacity) {
            throw std::invalid_argument("The prompt is too long for the current context. Shorten it and try again.");
        }
        std::vector<llama_token> tokens(-required);
        const int token_count = llama_tokenize(vocab, formatted.data(), formatted_size, tokens.data(), tokens.size(), true, true);
        if (token_count <= 0 || token_count > capacity) throw std::runtime_error("Could not tokenize the prompt.");

        RequestContext request(engine->context.get(), &cancellation);
        std::unique_ptr<llama_batch_ext, BatchDeleter> batch(llama_batch_ext_init(engine->context.get()));
        std::unique_ptr<llama_sampler, SamplerDeleter> sampler(llama_sampler_init_greedy());
        if (!batch || !sampler) throw std::runtime_error("Not enough memory to start this request.");
        for (int offset = 0; offset < token_count; offset += 128) {
            evaluate(engine->context.get(), batch.get(), tokens.data() + offset,
                     std::min(128, token_count - offset), offset, cancellation);
        }

        jclass stream_class = env->GetObjectClass(stream);
        if (!stream_class) return nullptr;
        jmethodID accept = env->GetMethodID(stream_class, "accept", "([B)V");
        env->DeleteLocalRef(stream_class);
        if (!accept) return nullptr;

        std::string output;
        int generated = 0;
        bool finished = false;
        while (generated < max_tokens) {
            if (cancellation.cancelled()) throw std::runtime_error("cancelled");
            const llama_token next = llama_sampler_sample(sampler.get(), engine->context.get(), -1);
            if (llama_vocab_is_eog(vocab, next)) { finished = true; break; }
            std::vector<char> piece(256);
            int length = llama_token_to_piece(vocab, next, piece.data(), piece.size(), 0, false);
            if (length < 0) {
                piece.resize(-length);
                length = llama_token_to_piece(vocab, next, piece.data(), piece.size(), 0, false);
            }
            if (length < 0) throw std::runtime_error("Could not read the model's reply.");
            output.append(piece.data(), length);
            if (length > 0) {
                jbyteArray chunk = env->NewByteArray(length);
                if (!chunk) return nullptr;
                env->SetByteArrayRegion(chunk, 0, length, reinterpret_cast<const jbyte *>(piece.data()));
                if (!env->ExceptionCheck()) env->CallVoidMethod(stream, accept, chunk);
                env->DeleteLocalRef(chunk);
                if (env->ExceptionCheck()) return nullptr;
            }
            ++generated;
            if (generated < max_tokens) {
                evaluate(engine->context.get(), batch.get(), &next, 1, token_count + generated - 1, cancellation);
            }
        }
        if (cancellation.cancelled()) throw std::runtime_error("cancelled");
        // Use real UTF-8 bytes across JNI, including emoji and non-Latin text.
        jbyteArray bytes = env->NewByteArray(output.size());
        if (!bytes) return nullptr;
        env->SetByteArrayRegion(bytes, 0, output.size(), reinterpret_cast<const jbyte *>(output.data()));
        jclass result_class = env->FindClass("com/loganbachman/pocketllm/inference/NativeGenerationResult");
        jmethodID constructor = env->GetMethodID(result_class, "<init>", "([BIZ)V");
        jobject result = env->NewObject(result_class, constructor, bytes, generated, !finished);
        env->DeleteLocalRef(bytes);
        env->DeleteLocalRef(result_class);
        return result;
    } catch (const std::invalid_argument & error) {
        throw_java(env, "java/lang/IllegalArgumentException", error.what());
    } catch (const std::exception & error) {
        const bool cancelled = cancellation.cancelled();
        throw_java(env, cancelled ? "java/util/concurrent/CancellationException" : "java/io/IOException",
                   cancelled ? "Request cancelled." : error.what());
    }
    return nullptr;
}
