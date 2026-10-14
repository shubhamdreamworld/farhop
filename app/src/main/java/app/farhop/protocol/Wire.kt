@file:OptIn(ExperimentalSerializationApi::class)

package app.farhop.protocol

import app.farhop.util.MeshLog
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor

/**
 * Wire format: every datagram on a link is one CBOR-encoded [Frame]. Field
 * names are short because CBOR encodes them as text keys.
 *
 * Link-level frames (HELLO, AUTH, HAVE, VOICE) are only meaningful between the
 * two phones on a link. BUNDLE carries an end-to-end encrypted DTN bundle that
 * relays store and forward without being able to read it. See docs/protocol.md.
 */
object Wire {
    const val VERSION = 1

    /** Hard upper bound on anything we try to parse: Nearby BYTES payloads cap near 32 KiB. */
    const val MAX_FRAME_BYTES = 32 * 1024
    const val MAX_BUNDLE_BYTES = 24 * 1024
    const val MAX_TEXT_CHARS = 4000

    private val cbor = Cbor { ignoreUnknownKeys = true }

    fun encode(frame: Frame): ByteArray = cbor.encodeToByteArray(Frame.serializer(), frame)

    fun decode(bytes: ByteArray): Frame? {
        if (bytes.isEmpty() || bytes.size > MAX_FRAME_BYTES) return null
        return try {
            cbor.decodeFromByteArray(Frame.serializer(), bytes)
        } catch (e: Exception) {
            MeshLog.w("undecodable frame (${bytes.size} B)")
            null
        }
    }

    fun encodeHeader(h: BundleHeader): ByteArray = cbor.encodeToByteArray(BundleHeader.serializer(), h)
    fun encodePayload(p: Payload): ByteArray = cbor.encodeToByteArray(Payload.serializer(), p)
    fun decodePayload(bytes: ByteArray): Payload? = try {
        cbor.decodeFromByteArray(Payload.serializer(), bytes)
    } catch (_: Exception) {
        null
    }

    fun encodeContactCard(c: ContactCard): ByteArray = cbor.encodeToByteArray(ContactCard.serializer(), c)
    fun decodeContactCard(bytes: ByteArray): ContactCard? = try {
        cbor.decodeFromByteArray(ContactCard.serializer(), bytes)
    } catch (_: Exception) {
        null
    }
}

object FrameType {
    const val HELLO = 1
    const val AUTH = 2
    const val BUNDLE = 3
    const val HAVE = 4
    const val VOICE = 5
    const val PING = 6
}

object BundleKind {
    const val TEXT = 1
    const val ACK = 2
    const val VOICE_NOTE = 3
}

/**
 * A push-to-talk burst that was transcribed on the sender's phone and sent as
 * an ordinary [BundleKind.TEXT] bundle. The body carries this prefix so a build
 * that knows nothing about it still shows something sensible; newer builds strip
 * it and draw a microphone glyph instead.
 */
object VoiceText {
    const val PREFIX = "🎙 " // "🎙 "
    fun isVoice(body: String): Boolean = body.startsWith(PREFIX)
    fun strip(body: String): String = if (isVoice(body)) body.substring(PREFIX.length) else body
    fun wrap(transcript: String): String = PREFIX + transcript.trim()
}

@Serializable
class Frame(
    val v: Int = Wire.VERSION,
    val t: Int,
    val hello: Hello? = null,
    val auth: Auth? = null,
    val bundle: Bundle? = null,
    /** HAVE: id of a bundle the peer now holds (so we stop offering it). */
    @ByteString val have: ByteArray? = null,
    val voice: VoiceFrame? = null,
)

/** First frame on a link. Carries public keys plus a fresh challenge nonce. */
@Serializable
class Hello(
    @ByteString val signPub: ByteArray,
    @ByteString val dhPub: ByteArray,
    val name: String,
    @ByteString val nonce: ByteArray,
    /** Whether this phone is willing to carry bundles for others. */
    val relay: Boolean,
    val caps: List<String> = emptyList(),
)

/** Proof of possession of the signing key: Ed25519 over the two nonces + both keys. */
@Serializable
class Auth(@ByteString val sig: ByteArray)

/**
 * Immutable, signed part of a bundle. Relays may read it to route and expire;
 * they cannot change it without the recipient noticing.
 */
@Serializable
class BundleHeader(
    @ByteString val id: ByteArray,
    @ByteString val src: ByteArray,
    @ByteString val srcDh: ByteArray,
    @ByteString val dst: ByteArray,
    val created: Long,
    val expires: Long,
    val kind: Int,
    val maxHops: Int,
)

@Serializable
class Bundle(
    val h: BundleHeader,
    /** Mutable: incremented by each relay. Not covered by the signature. */
    val hops: Int,
    @ByteString val eph: ByteArray,
    @ByteString val ct: ByteArray,
    @ByteString val sig: ByteArray,
)

/** Decrypted bundle content. Only the recipient ever sees this. */
@Serializable
class Payload(
    @ByteString val senderSignPub: ByteArray,
    val senderName: String,
    val text: String? = null,
    @ByteString val ackOf: ByteArray? = null,
    @ByteString val audio: ByteArray? = null,
)

/** One push-to-talk audio frame, encrypted with the link's voice key. */
@Serializable
class VoiceFrame(
    val talk: Int,
    val seq: Long,
    /** bit0 = first frame of a talk burst, bit1 = last frame. */
    val flags: Int,
    val codec: Int,
    @ByteString val ct: ByteArray,
)

object VoiceCodec {
    /** Raw PCM16 mono 16 kHz, 20 ms per frame. Every build understands this. */
    const val PCM16_16K = 1

    /** Opus, 16 kHz mono input, 20 ms packets (RFC 6716). Used only when the peer advertised [CAP_OPUS]. */
    const val OPUS_16K = 2

    /** [Hello.caps] entries announcing which codecs this phone can play. */
    const val CAP_PCM16 = "voice-pcm16"
    const val CAP_OPUS = "voice-opus"
}

/** What a QR code carries so two people can verify each other in person. */
@Serializable
class ContactCard(
    val v: Int = 1,
    val name: String,
    @ByteString val signPub: ByteArray,
    @ByteString val dhPub: ByteArray,
)
