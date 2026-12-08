package com.windstrom5.rebit.playback.ai

import android.content.Context
import android.util.Log
import com.windstrom5.rebit.separation.SpleeterStems
import com.windstrom5.rebit.separation.StemSeparator
import com.windstrom5.rebit.separation.UnetRunner
import org.tensorflow.lite.Delegate
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import org.tensorflow.lite.nnapi.NnApiDelegate
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Deezer's pretrained Spleeter 4-stem U-Net (vocals / drums / bass / other), exported
 * without its STFT by tools/export_spleeter_unet.py so it's plain TFLite ops: it runs on
 * the GPU delegate, NNAPI or the CPU, in that order of preference, without Flex.
 * The STFT, masks and inverse STFT around it are core-audio's [StemSeparator], the same
 * code the desktop app runs (checked against Deezer's TF graph at 62–66 dB SNR).
 *
 * Only in the Full edition (app/src/full/assets); [available] is false in Lite.
 */
class SpleeterNeuralSeparator(private val context: Context) : UnetRunner, AutoCloseable {

    private var interpreter: Interpreter? = null
    private var delegate: Delegate? = null
    private var backend = 0
    private var outputOrder = IntArray(0)   // TFLite output index for each SpleeterStems.FOUR stem
    private val input = direct(FLOATS)
    private val outputs = List(4) { direct(FLOATS) }

    /** Which backend is running, for the progress text. */
    var backendName: String = "CPU"
        private set

    val available: Boolean
        get() = context.assets.list("models")?.contains(MODEL) == true

    /** A fresh [StemSeparator] for one track; null when the model can't load. */
    fun newSeparator(onOutput: (List<FloatArray>) -> Unit): StemSeparator? =
        if (ensureLoaded()) StemSeparator(this, 4, onOutput) else null

    private fun ensureLoaded(): Boolean {
        if (interpreter != null) return true
        while (backend < BACKENDS.size) {
            if (tryLoad(BACKENDS[backend])) return true
            backend++
        }
        return false
    }

    private fun tryLoad(kind: String): Boolean = try {
        val options = Interpreter.Options()
        val d: Delegate? = when (kind) {
            "GPU" -> if (CompatibilityList().isDelegateSupportedOnThisDevice) GpuDelegate() else null
            "NNAPI" -> NnApiDelegate()
            else -> null
        }
        if (kind != "CPU" && d == null) error("$kind not supported here")
        if (d != null) options.addDelegate(d) else options.setNumThreads(Runtime.getRuntime().availableProcessors().coerceAtMost(4))
        val interp = Interpreter(model(), options)
        outputOrder = IntArray(4) { s ->
            (0 until interp.outputTensorCount).first { interp.getOutputTensor(it).name().contains(SpleeterStems.FOUR[s]) }
        }
        interpreter = interp
        delegate = d
        backendName = kind
        Log.i(TAG, "Spleeter 4-stem U-Net on $kind")
        true
    } catch (e: Throwable) {
        Log.w(TAG, "Spleeter U-Net can't use $kind: ${e.message}")
        false
    }

    private fun model(): MappedByteBuffer {
        val afd = context.assets.openFd("models/$MODEL")
        return FileInputStream(afd.fileDescriptor).use {
            it.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
        }
    }

    override fun run(mix: FloatArray): List<FloatArray> {
        while (true) {
            val interp = interpreter ?: error("Spleeter model unavailable")
            try {
                input.rewind()
                input.asFloatBuffer().put(mix)
                val outMap = HashMap<Int, Any>()
                for (s in 0 until 4) outMap[outputOrder[s]] = outputs[s].also { it.rewind() }
                interp.runForMultipleInputsOutputs(arrayOf(input), outMap)
                return outputs.map { b -> FloatArray(FLOATS).also { b.rewind(); b.asFloatBuffer().get(it) } }
            } catch (e: Throwable) {
                // A delegate can accept the model and still fail when it runs: step down a backend.
                Log.w(TAG, "U-Net failed on $backendName, falling back: ${e.message}")
                close()
                backend++
                if (!ensureLoaded()) throw e
            }
        }
    }

    override fun close() {
        interpreter?.close()
        interpreter = null
        (delegate as? AutoCloseable)?.close()
        delegate = null
    }

    companion object {
        private const val TAG = "SpleeterNeuralSeparator"
        const val MODEL = "spleeter_4stems_unet.tflite"
        private val BACKENDS = listOf("GPU", "NNAPI", "CPU")
        private const val FLOATS = StemSeparator.T * StemSeparator.F * 2

        private fun direct(floats: Int): ByteBuffer =
            ByteBuffer.allocateDirect(floats * 4).order(ByteOrder.nativeOrder())
    }
}
