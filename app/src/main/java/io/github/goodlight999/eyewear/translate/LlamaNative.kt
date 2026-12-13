package io.github.goodlight999.eyewear.translate

/** llama.cpp の JNI（app/src/main/cpp/llama_jni.cpp）。 */
object LlamaNative {
    init { System.loadLibrary("eyewear_llama") }

    @JvmStatic external fun nativeLoad(path: String, nThreads: Int, nCtx: Int): Long
    @JvmStatic external fun nativeGenerate(handle: Long, prompt: String, maxTokens: Int): String
    @JvmStatic external fun nativeCancel(handle: Long)
    @JvmStatic external fun nativeFree(handle: Long)
}
