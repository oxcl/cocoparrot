package app.coco.assistant.quick

import android.util.Log
import app.coco.assistant.voice.ModelFile
import app.coco.assistant.voice.fetch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream

sealed interface ModelState {
  data object None : ModelState
  data class Loading(val percent: Int) : ModelState
  data object Preparing : ModelState
  data object Failed : ModelState
  data object Here : ModelState
}

/** [Kirinki] on this phone: downloaded once, when it is asked for. */
class KirinkiStore(val folder: File, private val scope: CoroutineScope, private val open: (url: String) -> InputStream) {
  private val _state = MutableStateFlow(if (Kirinki.isReady(folder)) ModelState.Here else ModelState.None)
  val state: StateFlow<ModelState> = _state
  private var loading: Job? = null

  fun load() {
    if (loading?.isActive == true || _state.value == ModelState.Here) return
    _state.value = ModelState.Loading(0)
    loading = scope.launch(Dispatchers.IO) {
      try {
        var before = 0L
        for (file in FILES) {
          val to = File(folder, file.name)
          if (!to.exists()) fetch(file, to, open) { _state.value = ModelState.Loading(((before + it) * 100 / BYTES).toInt()) }
          before += file.bytes
        }
        _state.value = ModelState.Preparing
        Kirinki.prepare(folder)
        _state.value = ModelState.Here
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("Coco", "The speech model isn't here", e)
        _state.value = ModelState.Failed
      }
    }
  }

  fun remove() {
    loading?.cancel()
    folder.deleteRecursively()
    _state.value = ModelState.None
  }

  private companion object {
    /** Kirinki-110M v2 (CC BY 4.0), its ONNX version. */
    const val FROM = "https://huggingface.co/FeanorLabs/Kirinki-110M/resolve/8ac5740cafdc1a3b3dbb1d7af26cead32ed9e716/onnx"
    val FILES = listOf(
      ModelFile("$FROM/fb.bin", 82_240, "d3f0cf738c16426a00527ccc43eaa6e705f8d9ee5ea3066f7d598e26528e4cd8"),
      ModelFile("$FROM/window.bin", 1_600, "fe7adea534011c430ed2130bc0dd3595d1fe8f6a21a24ed0be5ef48043401f98"),
      ModelFile("$FROM/parakeet_vocab.json", 11_054, "e98fcf64e05e1e2d67941a35e8034034b672773f33a28e6d1414a304ced5ecad"),
      ModelFile("$FROM/joint_decision.onnx", 5_598_716, "6ed23fbb62b9856145b44e12e4035db1270907e768c129546decf0200ecc14ab"),
      ModelFile("$FROM/decoder.onnx", 15_752_956, "0964f9de80f622876d210517de9f8a232a4266ad94dae4e47d2a75b8305f1788"),
      ModelFile("$FROM/encoder.int8.onnx", 171_686_196, "30301478ed2c0f911c72f721bfd4d6adef471f22714bd3ef6a8bf56a1b356cb7"),
    )
    val BYTES = FILES.sumOf { it.bytes }
  }
}
