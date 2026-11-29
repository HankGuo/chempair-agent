package com.chempair.agent.ml

import android.content.Context
import android.util.Log
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/**
 * Thread-safe singleton JNI bridge into `libchempair_native.so` (`llama.cpp-omni`).
 * Strictly enforces single-active-model lifecycle so switching between `MiniCPM-V 4.7 1B`
 * and `MiniCPM-OCR 1.0` stays inside Huawei P30 Pro's 6-8 GB physical RAM budget.
 */
class NativeLlamaBridge private constructor(context: Context) {

    private val nativeLibDir: String = context.applicationInfo.nativeLibraryDir
    private val dispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "chempair-llama-jni").apply { priority = Thread.NORM_PRIORITY + 1 }
    }.asCoroutineDispatcher()

    @Volatile
    private var backendInitialized = false

    @Volatile
    private var loadedModelId: String? = null

    @Volatile
    private var cancelFlag = false

    private external fun init(nativeLibDir: String)
    private external fun load(modelPath: String): Int
    private external fun loadMmproj(mmprojPath: String, imageMaxSliceNums: Int): Int
    private external fun setMinicpmvVersionNative(version: Int)
    private external fun setImageMaxSliceNumsNative(n: Int)
    private external fun setEnableThinkingNative(enable: Boolean)
    private external fun getMinicpmvVersionNative(): Int
    private external fun setInferenceProfileNative(
        nCtx: Int,
        temperature: Float,
        topK: Int,
        topP: Float,
        nUbatch: Int,
    )
    private external fun prepare(): Int
    private external fun clearKvNative()
    private external fun systemInfo(): String
    private external fun processSystemPrompt(systemPrompt: String): Int
    private external fun processUserPrompt(userPrompt: String, predictLength: Int): Int
    private external fun generateNextToken(): String?
    private external fun prefillImage(imageData: ByteArray, imageSize: Int): Int
    private external fun fullReset()
    private external fun nativeCancelGeneration()
    private external fun unload()
    private external fun shutdown()
    private external fun nativeGetRssMb(): Long

    suspend fun ensureInitialized(): String = withContext(dispatcher) {
        if (!backendInitialized) {
            Log.i(TAG, CpuFeatures.summary())
            val variant = CpuFeatures.bestGgmlCpuVariant()
            if (variant != null) {
                runCatching { System.loadLibrary("ggml-cpu-$variant") }
                    .onFailure { Log.w(TAG, "ggml-cpu-$variant absent, using baseline") }
            }
            System.loadLibrary("chempair_native")
            init(nativeLibDir)
            backendInitialized = true
        }
        systemInfo()
    }

    suspend fun getRssMb(): Long = withContext(dispatcher) {
        if (!backendInitialized) -1L else nativeGetRssMb()
    }

    suspend fun ensureLoaded(
        paths: ResolvedModelPaths,
        imageMaxSliceNums: Int = 2,
        temperature: Float = 0.0f,
    ) = withContext(dispatcher) {
        ensureInitialized()
        require(paths.ready) { "Model files not present on device: ${paths.spec.id}" }

        if (loadedModelId == paths.spec.id) {
            setImageMaxSliceNumsNative(imageMaxSliceNums.coerceIn(1, 9))
            return@withContext
        }

        if (loadedModelId != null) {
            Log.i(TAG, "Unloading previous model $loadedModelId before loading ${paths.spec.id}")
            unload()
            loadedModelId = null
        }

        val rcModel = load(paths.ggufFile.absolutePath)
        check(rcModel == 0) { "Failed to load GGUF ${paths.ggufFile.name}: rc=$rcModel" }

        val rcProj = loadMmproj(paths.mmprojFile.absolutePath, imageMaxSliceNums.coerceIn(1, 9))
        check(rcProj == 0) { "Failed to load mmproj ${paths.mmprojFile.name}: rc=$rcProj" }

        setMinicpmvVersionNative(paths.spec.minicpmvVersion)
        setInferenceProfileNative(
            nCtx = paths.spec.recommendedNCtx,
            temperature = temperature,
            topK = 1,
            topP = 1.0f,
            nUbatch = 512,
        )
        val rcPrepare = prepare()
        check(rcPrepare == 0) { "Failed to prepare context for ${paths.spec.id}: rc=$rcPrepare" }
        setEnableThinkingNative(false)
        loadedModelId = paths.spec.id
        Log.i(TAG, "Loaded ${paths.spec.id} (mv=${getMinicpmvVersionNative()}, rss=${nativeGetRssMb()} MB)")
    }

    suspend fun runVisionTurn(
        imageBytes: ByteArray,
        systemPrompt: String?,
        userPrompt: String,
        maxTokens: Int = 384,
        clearBefore: Boolean = true,
        onToken: ((String) -> Unit)? = null,
    ): String = withContext(dispatcher) {
        check(loadedModelId != null) { "No model loaded in NativeLlamaBridge" }
        cancelFlag = false
        if (clearBefore) clearKvNative()

        if (!systemPrompt.isNullOrBlank()) {
            val rcSys = processSystemPrompt(systemPrompt)
            check(rcSys == 0) { "processSystemPrompt failed: rc=$rcSys" }
        }

        val rcImg = prefillImage(imageBytes, imageBytes.size)
        check(rcImg == 0) { "prefillImage failed: rc=$rcImg" }

        val rcUser = processUserPrompt(userPrompt, maxTokens)
        check(rcUser == 0) { "processUserPrompt failed: rc=$rcUser" }

        val sb = StringBuilder()
        while (!cancelFlag) {
            val piece = generateNextToken() ?: break
            if (piece.isNotEmpty()) {
                sb.append(piece)
                onToken?.invoke(piece)
            }
        }
        sb.toString()
    }

    suspend fun unloadCurrentModel() = withContext(dispatcher) {
        if (loadedModelId != null) {
            unload()
            loadedModelId = null
        }
    }

    fun cancelGeneration() {
        cancelFlag = true
        if (backendInitialized && loadedModelId != null) {
            runCatching { nativeCancelGeneration() }
        }
    }

    fun currentModelId(): String? = loadedModelId

    companion object {
        private const val TAG = "NativeLlamaBridge"

        @Volatile
        private var instance: NativeLlamaBridge? = null

        fun getInstance(context: Context): NativeLlamaBridge =
            instance ?: synchronized(this) {
                instance ?: NativeLlamaBridge(context.applicationContext).also { instance = it }
            }
    }
}
