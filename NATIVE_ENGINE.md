# GGUF model loading

PLLM-10 uses llama.cpp v1.3.0, commit e805ea6e42950253a1e01e3eb66f7fb147d5648b.
CMake downloads the source archive on the first native build and verifies its SHA-256.
Its MIT notice is packaged in assets/licenses/llama.cpp.txt.

The initial build supports ARM64 Android 10+ with the CPU backend, four threads,
and a 2,048-token context. GPU/NPU acceleration and prompt generation are not part
of this requirement. No model weights are bundled with the APK.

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
