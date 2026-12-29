package app.coco.assistant.call

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription

/** The connection of a call: [audio] over WebRTC, straight to and from OpenAI. Close it exactly once. */
class VoiceLink(context: Context, private val audio: CallAudio, private val onConnected: () -> Unit, private val onLost: () -> Unit) {
  private val factory: PeerConnectionFactory
  private val connection: PeerConnection

  init {
    PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions())
    factory = PeerConnectionFactory.builder().setAudioDeviceModule(audio.module).createPeerConnectionFactory()
    val config = PeerConnection.RTCConfiguration(emptyList()).apply { bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE }
    connection = checkNotNull(factory.createPeerConnection(config, Observer())) { "WebRTC didn't start" }
    // Quiet sound isn't made louder: people far away would be too.
    val source = factory.createAudioSource(MediaConstraints().apply { mandatory += MediaConstraints.KeyValuePair("googAutoGainControl", "false") })
    connection.addTrack(factory.createAudioTrack("microphone", source))
    connection.createDataChannel("oai-events", DataChannel.Init())
  }

  /** What to send to the other side. It doesn't wait for this phone's addresses: the other side has public ones, and learns ours when we call it there. */
  suspend fun offer(): String {
    val sdp = CompletableDeferred<SessionDescription>()
    connection.createOffer(Sdp(sdp::complete, sdp::completeExceptionally), MediaConstraints())
    val offer = sdp.await()
    set(offer, connection::setLocalDescription)
    return offer.description
  }

  suspend fun answer(sdp: String) = set(SessionDescription(SessionDescription.Type.ANSWER, sdp), connection::setRemoteDescription)

  fun close() {
    connection.dispose()
    factory.dispose()
  }

  private suspend fun set(sdp: SessionDescription, setter: (SdpObserver, SessionDescription) -> Unit) {
    val done = CompletableDeferred<Unit>()
    setter(Sdp({ }, done::completeExceptionally) { done.complete(Unit) }, sdp)
    done.await()
  }

  private class Sdp(val created: (SessionDescription) -> Unit, val failed: (Throwable) -> Unit, val set: () -> Unit = {}) : SdpObserver {
    override fun onCreateSuccess(sdp: SessionDescription) = created(sdp)
    override fun onSetSuccess() = set()
    override fun onCreateFailure(error: String?) = failed(IllegalStateException("WebRTC: $error"))
    override fun onSetFailure(error: String?) = failed(IllegalStateException("WebRTC: $error"))
  }

  /** Called on WebRTC's own thread. */
  private inner class Observer : PeerConnection.Observer {
    override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
      when (state) {
        PeerConnection.PeerConnectionState.CONNECTED -> onConnected()
        PeerConnection.PeerConnectionState.FAILED -> onLost()
        else -> Unit // DISCONNECTED may recover
      }
    }

    override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>?) {
      (receiver.track() as? AudioTrack)?.addSink { sound, _, rate, channels, _, _ -> audio.play(sound, rate, channels) }
    }

    override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) = Unit
    override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
    override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) = Unit
    override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
    override fun onIceCandidate(candidate: IceCandidate?) = Unit
    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
    override fun onAddStream(stream: MediaStream?) = Unit
    override fun onRemoveStream(stream: MediaStream?) = Unit
    override fun onDataChannel(channel: DataChannel?) = Unit
    override fun onRenegotiationNeeded() = Unit
  }
}
