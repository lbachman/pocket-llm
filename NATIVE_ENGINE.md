# Local GGUF inference

PLLM-10 uses llama.cpp v1.3.0, commit e805ea6e42950253a1e01e3eb66f7fb147d5648b.
CMake downloads the source archive on the first native build and verifies its SHA-256.
Its MIT notice is packaged in assets/licenses/llama.cpp.txt.

The initial build supports ARM64 Android 10+ with the CPU backend, four threads,
and a 2,048-token context. PLLM-2 adds single-prompt generation; GPU/NPU
acceleration is not included. No model weights are bundled with the APK.

Install NDK 30.0.16248370 and CMake 3.31.6 through Android Studio's SDK Manager
for a standard build. A project-local NDK at .native-tools/android-ndk-r30 is also
detected. tools/build-android.ps1 adds .native-tools/cmake/bin to PATH when present.
The local.properties cmake.dir setting also points Android Studio at that local
CMake installation on this development machine; it is machine-specific.
Build with Android Studio's bundled JDK, or another compatible JDK 17+.

Load/unload calls are serialized on a dedicated worker. A cancelled load frees
any model/context allocated by the engine. Switching frees the old model before
opening the new one; a failed switch leaves no model loaded. Configuration changes
retain the ViewModel/session; clearing the ViewModel closes it on its worker.
Unloading preserves imported files. Loading is always explicit after app restart.

Validation: unit tests cover switching, failure recovery, cancellation, concurrent
load rejection and cleanup during shutdown. Android instrumentation tests exercise
the JNI library with invalid input and optionally a real model, passed through
the instrumentation argument modelPath (a path readable by the test app).
For device fixtures, use the debug app's private cache via adb exec-in run-as;
files pushed by adb into Android/data can be inaccessible to instrumentation.
Keep these fixtures separate from imported models and remove them after testing.

On a personal device, install the debug and test APKs with `adb install -r`, then
run `adb shell am instrument -w -r` with the desired `-e class` / `-e modelPath`
arguments and `com.loganbachman.pocketllm.test/androidx.test.runner.AndroidJUnitRunner`.
Use a disposable device for Gradle's `connectedDebugAndroidTest`: its runner
uninstalls the app after testing, removing private app data and imported models.

## Prompt submission (PLLM-2)

Send requires a nonblank prompt and a ready model. The session snapshots the exact
draft and serializes generation on the same worker used for model loading. A
running request blocks duplicate sends and model changes. Draft editing remains
available, and a failed request preserves both the draft and the loaded model.

The native engine formats one user message with the GGUF's embedded chat template,
tokenizes it and checks the actual context budget before evaluation. Unsupported
templates fail explicitly. Each independent request clears the KV state before
and after evaluation. Generated token bytes stream to the current conversation turn as complete UTF-8 characters become available.
The initial decoder uses greedy sampling with a maximum of 256 output tokens;
the UI identifies replies stopped at that limit. JNI passes UTF-8 byte arrays.

Generation closes its sampler and batch on all paths. Closing the session requests
cancellation through llama.cpp's CPU abort callback before destroying the model.
Native kernels are optimized in debug APKs as well as release APKs.

## Stop generation (PLLM-5)

While a reply is running, the composer replaces Send with Stop. Stop signals the
same cancellation flag checked during prompt evaluation and token decoding by
llama.cpp, including its CPU abort callback. The composer shows Stopping and
blocks another send or model change until native cleanup finishes. The loaded
model then returns to Ready without a reload.

Stopped replies keep the complete UTF-8 text displayed before Stop, with a neutral
Stopped label (including when stopped before the first token). Later token
callbacks are ignored. The prompt draft and earlier turns are preserved, and
rotation retains both an active stop request and the stopped result.

The real-model instrumentation checks generation, fresh contexts on repeat sends,
Unicode prompts, overlong input, cancellation and subsequent reuse. The separate
PromptSubmissionEndToEndTest uses a disposable imported-model record to test the
actual Load/Send/reply UI and recreation, and removes only its own test record.
