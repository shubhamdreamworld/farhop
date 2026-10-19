@file:OptIn(ExperimentalSerializationApi::class)

package app.farhop.protocol

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * A trip configuration pack: one QR at the trailhead configures a whole
 * team's phones in a tap. Channels (name + passphrase + lifetime), groups
 * with their member cards, who to star, and a few field settings.
 *
 * Nothing in a pack can create consent: a group member is added only with the
 * keys in the pack, and chat still needs the usual mutual yes. Channels are
 * joined (they are symmetric by design). Encoded as deflated CBOR; a pack for
 * a dozen members and a few channels fits one dense QR.
 */
@Serializable
class TripPack(
    val v: Int = 1,
    val name: String,
    val channels: List<Channel> = emptyList(),
    val groups: List<Group> = emptyList(),
    /** Node ids (hex) to star: emergency contacts, voice notes play out loud. */
    val star: List<String> = emptyList(),
    val shareLocation: Boolean? = null,
    val sosListen: Boolean? = null,
    val nightMode: Boolean? = null,
) {
    @Serializable
    class Channel(val name: String, val passphrase: String, val hours: Int)

    @Serializable
    class Group(@ByteString val id: ByteArray, val name: String, @ByteString val creator: ByteArray, val members: List<MemberCard>)

    companion object {
        const val PREFIX = "farhop://trip?d="
        /** Base64url inflates by 4/3 and a byte-mode QR (version 40, EC L) holds 2,953 chars: 2,000 raw bytes is the ceiling. */
        const val MAX_BYTES = 2_000
        private val cbor = Cbor { ignoreUnknownKeys = true }

        fun encode(p: TripPack): ByteArray {
            val raw = cbor.encodeToByteArray(serializer(), p)
            val d = Deflater(Deflater.BEST_COMPRESSION, true)
            d.setInput(raw); d.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            while (!d.finished()) { val n = d.deflate(buf); out.write(buf, 0, n) }
            d.end()
            return out.toByteArray()
        }

        fun decode(bytes: ByteArray): TripPack? {
            if (bytes.isEmpty() || bytes.size > 64 * 1024) return null
            val inf = Inflater(true)
            inf.setInput(bytes)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            try {
                while (!inf.finished()) {
                    val n = inf.inflate(buf)
                    if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                    out.write(buf, 0, n)
                    if (out.size() > 256 * 1024) return null
                }
            } catch (_: Exception) {
                return null
            } finally {
                inf.end()
            }
            val p = runCatching { cbor.decodeFromByteArray(serializer(), out.toByteArray()) }.getOrNull() ?: return null
            return if (isSane(p)) p else null
        }

        fun isSane(p: TripPack): Boolean =
            p.v == 1 && p.name.isNotBlank() && p.name.length <= 40 &&
                p.channels.size <= 8 && p.channels.all { it.name.isNotBlank() && it.name.length <= 32 && it.passphrase.length in 4..64 && it.hours in 1..(24 * 14) } &&
                p.groups.size <= 8 && p.groups.all { g -> g.id.size == 16 && g.creator.size == 16 && g.name.isNotBlank() && g.members.size in 1..50 && g.members.all { it.signPub.size == 32 && it.dhPub.size == 32 && (it.kemHash == null || it.kemHash.size == 32) } } &&
                p.star.size <= 50 && p.star.all { it.length == 32 }
    }
}
