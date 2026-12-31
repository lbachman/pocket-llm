#include <jni.h>
#include <llama.h>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>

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
