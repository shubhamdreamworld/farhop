@file:OptIn(ExperimentalSerializationApi::class)

package app.farhop.protocol

import app.farhop.util.MeshLog
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor

/**
 * Wire format v2: every datagram on a link is one CBOR-encoded [Frame]. Field
 * names are short because CBOR encodes them as text keys.
 *
 * Link setup:  PROBE ⇄ PROBE, then either HELLO(+AUTH) between contacts or
 *              strangers who opted in, or RELAY_HELLO for an anonymous link that
 *              only moves bundles. Then SUMMARY ⇄ SUMMARY and BUNDLE/HAVE.
 * BUNDLE carries an end-to-end encrypted DTN bundle that relays store and
 * forward without being able to read it. See docs/protocol.md.
 */
object Wire {
    const val VERSION = 2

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

    /** Cuts at a code-point boundary so an emoji is never split in half. */
    fun clip(text: String, max: Int = MAX_TEXT_CHARS): String {
        if (text.length <= max) return text
        var end = max
        if (Character.isHighSurrogate(text[end - 1])) end--
        return text.substring(0, end)
    }

    fun encodeHeader(h: BundleHeader): ByteArray = cbor.encodeToByteArray(BundleHeader.serializer(), h)
    fun encodePayload(p: Payload): ByteArray = cbor.encodeToByteArray(Payload.serializer(), p)
    fun decodePayload(bytes: ByteArray): Payload? = try {
        cbor.decodeFromByteArray(Payload.serializer(), bytes)
    } catch (_: Exception) {
        null
    }

    fun encodeHello(h: HelloBody): ByteArray = cbor.encodeToByteArray(HelloBody.serializer(), h)
    fun decodeHello(bytes: ByteArray): HelloBody? = try {
        cbor.decodeFromByteArray(HelloBody.serializer(), bytes)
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
    const val PROBE = 1
    const val HELLO = 2
    const val AUTH = 3
    const val RELAY_HELLO = 4
    const val SUMMARY = 5
    const val BUNDLE = 6
    const val HAVE = 7
    const val VOICE = 8
    const val PING = 9
}

object BundleKind {
    const val TEXT = 1
    const val ACK = 2
    const val VOICE_NOTE = 3
    /** "I'd like to be friends": the only thing a non-friend may ever send. */
    const val REQUEST = 4
    /** "Yes": consent is now mutual. */
    const val ACCEPT = 5
    /** The sender's status line, fanned out to friends. */
    const val STATUS = 6
    /** Group creation / membership update, one per member. */
    const val GROUP_INVITE = 7
    /** A group message, sealed separately for each member. */
    const val GROUP_TEXT = 8
    /** The sender left the group. */
    const val GROUP_LEAVE = 9
    /** A photo or short video: its description and thumbnail (see [MediaMeta]); the bytes follow as [MEDIA_CHUNK]s. */
    const val MEDIA_META = 10
    /** One slice of a media file. */
    const val MEDIA_CHUNK = 11
    /** "Remove this message on your side too"; `ackOf` names the message. Either party may send it. */
    const val DELETE = 12
    /** Distress: position, battery, note; sealed to each friend (private tier) or on the universal channel. */
    const val SOS = 13
    /** A position pin or a "where I am" ping, sealed to one friend. */
    const val WAYPOINT = 14
    /** Broadcast on an ephemeral channel: symmetric key from name + passphrase, flooded to everyone, opened by members. */
    const val CHANNEL = 15
    /** Sent right after a handshake, sealed with the new chain, so each side learns the other really holds it. */
    const val CHAIN_PING = 16
    /** A friend asks this phone's on-device AI to do a small job (translate a message...). */
    const val AI_REQUEST = 17
    /** The answer to an [AI_REQUEST]. */
    const val AI_RESPONSE = 18
    /** "I can give you this AI model file, phone to phone": a [ModelOffer] with a one-time token. */
    const val MODEL_OFFER = 19
    /** "Yes, send it" (or `decline`), echoing the offer's token. The file then goes over a separate Wi-Fi link. */
    const val MODEL_ACCEPT = 20

    /** Relay and delivery order (lower first), after the spec's Emergency > Audio > Text > Media. */
    fun priority(kind: Int): Int = when (kind) {
        SOS -> 0
        ACK, REQUEST, ACCEPT, DELETE, MODEL_OFFER, MODEL_ACCEPT -> 1
        TEXT, STATUS, WAYPOINT, GROUP_TEXT, GROUP_INVITE, GROUP_LEAVE, CHANNEL, AI_REQUEST, AI_RESPONSE -> 2
        MEDIA_META -> 2
        else -> 3
    }
}

/** One group member as carried inside an invite. KEM keys travel in Hellos, so only their hash is here. */
@Serializable
class MemberCard(
    val name: String,
    @ByteString val signPub: ByteArray,
    @ByteString val dhPub: ByteArray,
    @ByteString val kemHash: ByteArray? = null,
)

/** Everything a member needs to take part in a group. */
@Serializable
class GroupCard(
    @ByteString val id: ByteArray,
    val name: String,
    @ByteString val creator: ByteArray,
    val members: List<MemberCard>,
)

/** Bit flags in [BundleHeader.mode] saying which secrets went into the bundle key. */
object BundleMode {
    /** X25519 ephemeral-static + static-static (always present). */
    const val STATIC = 1
    /** A per-contact, per-period chain key established on a direct link (forward secrecy). */
    const val RATCHET = 2
    /** An ML-KEM-768 encapsulation to the recipient's KEM key (post-quantum). */
    const val PQ = 4
    /** Sealed with a shared channel key instead of a recipient's keys; `dst` is the channel id, `eph` carries the nonce. */
    const val CHANNEL = 8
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
    val probe: Probe? = null,
    /** Clear identity Hello (both sides opted in to meeting strangers). */
    val hello: HelloBody? = null,
    /** Identity Hello sealed under the pair key of the contact the PROBE matched. */
    @ByteString val helloEnc: ByteArray? = null,
    val auth: Auth? = null,
    val relayHello: RelayHello? = null,
    val summary: Summary? = null,
    val bundle: Bundle? = null,
    /** HAVE: id of a bundle the peer now holds (so we stop offering it). */
    @ByteString val have: ByteArray? = null,
    val voice: VoiceFrame? = null,
    /** PING: the sender's capabilities now (replaces its Hello.caps for this link). Old builds ignore PING. */
    val caps: List<String>? = null,
)

/**
 * First frame on a link: reveals nothing about who we are. [tags] are pairwise
 * presence tags (see [Presence]); [nonce] binds the rest of the handshake.
 */
@Serializable
class Probe(
    val epoch: Long,
    @ByteString val nonce: ByteArray,
    /** Concatenated 8-byte tags (see [Presence]); one byte string keeps CBOR compact. */
    @ByteString val tags: ByteArray,
    /** Willing to introduce ourselves to phones that are not yet contacts. */
    val open: Boolean,
    /** Willing to carry bundles for others on this link. */
    val relay: Boolean,
) {
    fun tagList(): List<ByteArray> = (0 until tags.size / Presence.TAG_BYTES).map { i ->
        tags.copyOfRange(i * Presence.TAG_BYTES, (i + 1) * Presence.TAG_BYTES)
    }

    companion object {
        fun joinTags(tags: List<ByteArray>): ByteArray {
            val out = ByteArray(tags.size * Presence.TAG_BYTES)
            tags.forEachIndexed { i, t -> System.arraycopy(t, 0, out, i * Presence.TAG_BYTES, Presence.TAG_BYTES) }
            return out
        }
    }
}

/** Identity material for a link. Sent clear to strangers (if open) or sealed to a matched contact. */
@Serializable
class HelloBody(
    @ByteString val signPub: ByteArray,
    @ByteString val dhPub: ByteArray,
    @ByteString val kemPub: ByteArray,
    /** Fresh X25519 key for this link: the root of the forward-secret chain. */
    @ByteString val ephPub: ByteArray,
    val name: String,
    val relay: Boolean,
    val caps: List<String> = emptyList(),
    /** Our status line; only meaningful to a contact (strangers get a sealed Hello they cannot read anyway). */
    val status: String = "",
)

/** Proof of possession of the signing key: Ed25519 over both probe nonces and both signing keys. */
@Serializable
class Auth(@ByteString val sig: ByteArray)

/** An anonymous relay-only link: no identities, bundles only. */
@Serializable
class RelayHello(@ByteString val session: ByteArray)

@Serializable
class BloomWire(@ByteString val bits: ByteArray, val k: Int)

/** "What I hold" and "what I know was delivered", as Bloom filters. */
@Serializable
class Summary(
    val have: BloomWire,
    val delivered: BloomWire,
    /** Number of bundles held, so the peer can size its offers. */
    val held: Int,
    /** Exact set-difference sketch of everything held or delivered (see [Sketch]); absent on old versions. */
    @ByteString val sketch: ByteArray? = null,
)

/**
 * Immutable, signed part of a bundle. Relays may read it to route and expire;
 * they cannot change it without the recipient noticing.
 */
@Serializable
class BundleHeader(
    @ByteString val id: ByteArray,
    @ByteString val src: ByteArray,
    /** Sender's signing key, so every relay can verify [Bundle.sig] and `src` before storing. */
    @ByteString val srcSign: ByteArray,
    @ByteString val srcDh: ByteArray,
    @ByteString val dst: ByteArray,
    val created: Long,
    val expires: Long,
    val kind: Int,
    val maxHops: Int,
    /** [BundleMode] flags. */
    val mode: Int,
    /** Chain id + period when [BundleMode.RATCHET] is set. */
    @ByteString val chain: ByteArray? = null,
    val period: Long = 0,
    /** ML-KEM ciphertext when [BundleMode.PQ] is set. */
    @ByteString val kem: ByteArray? = null,
)

@Serializable
class Bundle(
    val h: BundleHeader,
    /** Mutable: incremented by each relay. Not covered by the signature. */
    val hops: Int,
    /** Mutable: remaining spray copies (binary Spray-and-Wait). Not covered by the signature. */
    val copies: Int,
    @ByteString val eph: ByteArray,
    @ByteString val ct: ByteArray,
    @ByteString val sig: ByteArray,
)

/** Decrypted bundle content. Only the recipient ever sees this. */
@Serializable
data class Payload(
    @ByteString val senderSignPub: ByteArray,
    val senderName: String,
    val text: String? = null,
    @ByteString val ackOf: ByteArray? = null,
    @ByteString val audio: ByteArray? = null,
    /** Random filler so ciphertext sizes fall into fixed buckets. Ignored on read. */
    @ByteString val pad: ByteArray? = null,
    /** STATUS / REQUEST: the sender's status line. */
    val status: String? = null,
    /** GROUP_TEXT / GROUP_LEAVE: which group. */
    @ByteString val groupId: ByteArray? = null,
    /** GROUP_INVITE: the group and its members. */
    val group: GroupCard? = null,
    /** MEDIA_META: what is coming. */
    val media: MediaMeta? = null,
    /** MEDIA_CHUNK: one slice. */
    val chunk: MediaChunk? = null,
    /** ACK: how many hops the acknowledged bundle had travelled when it arrived (three-state receipts). */
    val hops: Int? = null,
    /** SOS: where and how the sender is. */
    val sos: SosBody? = null,
    /** WAYPOINT: a position. */
    val waypoint: Waypoint? = null,
    /** AI_REQUEST / AI_RESPONSE: the job and, in a response, its answer. */
    val ai: AiJob? = null,
    /** MODEL_OFFER / MODEL_ACCEPT: which model file, and the token that opens the copy link. */
    val model: ModelOffer? = null,
    /** CHANNEL (inside the channel ciphertext): nothing extra; `text` carries the message. */
)

/** A distress message. Position is optional: a phone without a fix still shouts. */
@Serializable
class SosBody(
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyM: Int? = null,
    val battery: Int? = null,
    val note: String? = null,
    val at: Long,
    /** True when the alarm was cancelled ("I am fine now"). */
    val cancel: Boolean = false,
    /** When the position was fixed (a cached fix can be much older than [at]). Absent on old builds. */
    val fixAt: Long? = null,
)

/** A pin or a live-position ping. [kind]: 0 = where I am, 1 = rendezvous, 2 = hazard, 3 = camp. */
@Serializable
class Waypoint(
    val lat: Double,
    val lon: Double,
    val accuracyM: Int? = null,
    val label: String? = null,
    val kind: Int = 0,
    val at: Long,
    /** Set when the pin is meant for a whole group (fan-out per member). */
    @ByteString val groupId: ByteArray? = null,
)

/**
 * Describes a photo or short video before its bytes arrive. Photos are small
 * (at most [Media.MAX_IMAGE_BYTES]) and travel through the mesh like text;
 * videos are larger and only ever cross a direct link ([direct]), so no other
 * phone carries them. The receiver reassembles [chunks] slices of
 * [chunkBytes] and checks [sha256] before showing anything.
 */
@Serializable
class MediaMeta(
    @ByteString val id: ByteArray,
    val mime: String,
    val width: Int,
    val height: Int,
    val durationMs: Int,
    val totalBytes: Int,
    val chunkBytes: Int,
    val chunks: Int,
    @ByteString val sha256: ByteArray,
    /** Tiny WebP preview shown while the rest arrives. */
    @ByteString val thumb: ByteArray? = null,
    val caption: String? = null,
    val direct: Boolean = false,
)

@Serializable
class MediaChunk(
    @ByteString val id: ByteArray,
    val index: Int,
    @ByteString val data: ByteArray,
    /** Repair symbol (rateless coding, see [Fountain]): coefficients come from this seed; null = the plain slice [index]. */
    val seed: Int? = null,
)

/** Size rules for media, shared by sender, receiver and the UI. */
object Media {
    /** Slice size chosen so one chunk payload fits the 16 KiB padding bucket. */
    const val CHUNK_BYTES = 15 * 1024
    /** Photos are shrunk until they fit; this is 8 chunks through the mesh. */
    const val MAX_IMAGE_BYTES = 120 * 1024
    const val MAX_VIDEO_BYTES = 2_500_000
    const val MAX_VIDEO_MS = 15_000
    const val MAX_THUMB_BYTES = 8 * 1024
    const val MAX_CHUNKS = (MAX_VIDEO_BYTES + CHUNK_BYTES - 1) / CHUNK_BYTES + 1
    const val MIME_IMAGE = "image/webp"
    const val MIME_VIDEO = "video/mp4"

    fun isVideo(mime: String) = mime.startsWith("video/")
    fun isAudio(mime: String) = mime.startsWith("audio/")
    /** Farhop voice note: a run of Opus packets, see [app.farhop.audio.VoiceNote]. */
    const val MIME_NOTE = "audio/x-farhop-note"
    const val MAX_NOTE_BYTES = 64 * 1024
    const val MAX_NOTE_MS = 15_000
    fun chunkCount(totalBytes: Int, chunkBytes: Int = CHUNK_BYTES) = (totalBytes + chunkBytes - 1) / chunkBytes

    /** Structural sanity of a META before anything is stored for it. */
    fun isSane(m: MediaMeta): Boolean =
        m.id.size == 16 && m.sha256.size == 32 && m.width in 1..4096 && m.height in 1..4096 &&
            m.durationMs in 0..MAX_VIDEO_MS && m.chunkBytes in 1..CHUNK_BYTES && m.totalBytes >= 1 &&
            m.totalBytes <= (if (isVideo(m.mime)) MAX_VIDEO_BYTES else if (isAudio(m.mime)) MAX_NOTE_BYTES else MAX_IMAGE_BYTES) &&
            m.chunks == chunkCount(m.totalBytes, m.chunkBytes) && m.chunks <= MAX_CHUNKS &&
            (m.thumb == null || m.thumb.size <= MAX_THUMB_BYTES) && (m.mime == MIME_IMAGE || m.mime == MIME_VIDEO || m.mime == MIME_NOTE) &&
            (m.caption == null || m.caption.length <= 500)

    /** Expected size of slice [index] of a file of [totalBytes]. */
    fun sliceSize(index: Int, totalBytes: Int, chunkBytes: Int): Int {
        val n = chunkCount(totalBytes, chunkBytes)
        return if (index < n - 1) chunkBytes else totalBytes - (n - 1) * chunkBytes
    }
}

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

    /** [HelloBody.caps] entries announcing which codecs this phone can play. */
    const val CAP_PCM16 = "voice-pcm16"
    const val CAP_OPUS = "voice-opus"
}

/**
 * What a QR code carries so two people can verify each other in person. The
 * ML-KEM key is too large for a scannable code, so only its hash is bound here
 * and the key itself arrives in the first Hello.
 */
@Serializable
class ContactCard(
    val v: Int = 2,
    val name: String,
    @ByteString val signPub: ByteArray,
    @ByteString val dhPub: ByteArray,
    @ByteString val kemHash: ByteArray? = null,
)

/**
 * A small job for an on-device AI, this phone's or a friend's ("inference as a mesh service").
 * [id] pairs the response with the request. In a response, [result] or [error] is set, plus what
 * ran it. Optional in [Payload]: builds without it ignore the key (CBOR, ignoreUnknownKeys).
 */
@Serializable
class AiJob(
    @ByteString val id: ByteArray,
    val task: Int,
    val text: String,
    /** TRANSLATE: the target language, in English ("Hindi"). One of [LANGUAGES]. */
    val target: String? = null,
    val result: String? = null,
    val error: String? = null,
    /** Which model answered (e.g. "nano-v4-fast") and how long it ran on the helper. */
    val model: String? = null,
    val ms: Long? = null,
    /** What kind of model answered: [TIER_BUILT_IN] or [TIER_DOWNLOADED]. */
    val tier: Int? = null,
    /** How long the request waited on the helper for Farhop to be on screen. */
    val waitedMs: Long? = null,
) {
    /** A request a helper will run: known task, sane id, short text, a target language it knows. */
    fun isServable(): Boolean =
        id.size in 4..16 && text.isNotBlank() && text.length <= MAX_TEXT &&
            when (task) {
                TRANSLATE -> target in LANGUAGES
                EXPLAIN, SUMMARIZE -> target == null
                else -> false
            }

    companion object {
        const val TRANSLATE = 1
        const val EXPLAIN = 2
        const val SUMMARIZE = 3
        /** Longest text accepted in a job: keeps bundles small and prompts inside the model's window. */
        const val MAX_TEXT = 2_000
        /** Target languages a helper accepts (the prompt is built from these words, nothing else). */
        val LANGUAGES = setOf("Hindi", "English")
        /** Built into the phone (Gemini Nano through AICore): capability "ai1". */
        const val TIER_BUILT_IN = 1
        /** A model downloaded into Farhop (MediaPipe LLM Inference): capability "ai2". */
        const val TIER_DOWNLOADED = 2

        fun answer(job: AiJob, result: String? = null, error: String? = null, model: String? = null, ms: Long? = null, tier: Int? = null, waitedMs: Long? = null) =
            AiJob(job.id, job.task, "", job.target, result, error, model, ms, tier, waitedMs)
    }
}

/**
 * A friend offers one of Farhop's known model files (by [spec], an enum name), or accepts one.
 * The receiver checks the file against its OWN table of sizes and SHA-256 hashes, never against
 * [bytes] or [sha256] here, so a friend can only ever hand over the exact published file.
 * [token] (16 random bytes, inside the sealed bundle) names both ends of the copy link.
 */
@Serializable
class ModelOffer(
    val spec: String,
    val bytes: Long,
    @ByteString val sha256: ByteArray,
    @ByteString val token: ByteArray,
    val decline: Boolean = false,
)
