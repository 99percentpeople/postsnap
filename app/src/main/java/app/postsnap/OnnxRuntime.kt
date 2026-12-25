package app.postsnap

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.SystemClock
import android.util.Log

/**
 * Shared offline ONNX Runtime Mobile helper used by both [DocAligner] and [PpOcrEngine].
 * Uses XNNPACK ARM64 SIMD acceleration when available and safely falls back to standard CPU EP.
 */
internal object OnnxRuntime {
    private const val TAG = "PostSnapOnnx"

    @Volatile
    private var environment: OrtEnvironment? = null

    fun env(): OrtEnvironment? {
        environment?.let { return it }
        return synchronized(this) {
            environment ?: runCatching { OrtEnvironment.getEnvironment() }
                .onFailure { Log.w(TAG, "ONNX Runtime environment unavailable", it) }
                .getOrNull()
                ?.also { environment = it }
        }
    }

    fun loadAssetSession(
        context: Context,
        assetPath: String,
        threads: Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 4),
        useXnnpack: Boolean = true
    ): OrtSession? {
        val ortEnv = env() ?: return null
        val t0 = SystemClock.elapsedRealtime()
        val bytes = runCatching {
            context.assets.open(assetPath).use { it.readBytes() }
        }.onFailure {
            Log.e(TAG, "Missing ONNX asset: $assetPath", it)
        }.getOrNull() ?: return null

        fun createWith(enableXnnpack: Boolean): OrtSession {
            val opts = OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                setIntraOpNumThreads(threads)
                setInterOpNumThreads(1)
                if (enableXnnpack) {
                    runCatching {
                        addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
                    }
                }
            }
            return try {
                ortEnv.createSession(bytes, opts)
            } finally {
                opts.close()
            }
        }

        val session = if (useXnnpack) {
            runCatching { createWith(enableXnnpack = true) }
                .recoverCatching { err ->
                    Log.w(TAG, "XNNPACK init failed for $assetPath, falling back to CPU EP", err)
                    createWith(enableXnnpack = false)
                }
                .onFailure { Log.e(TAG, "Failed to create ORT session for $assetPath", it) }
                .getOrNull()
        } else {
            runCatching { createWith(enableXnnpack = false) }
                .onFailure { Log.e(TAG, "Failed to create ORT session for $assetPath", it) }
                .getOrNull()
        }

        if (session != null) {
            Log.i(
                TAG,
                "Loaded $assetPath (${bytes.size / 1024}KB) in ${SystemClock.elapsedRealtime() - t0}ms (threads=$threads)"
            )
        }
        return session
    }
}
