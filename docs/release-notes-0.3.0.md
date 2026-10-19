## Farhop 0.3.0 — the mesh gets smarter

**Fixed: messages that sometimes never arrived.** A forward-secret key chain is created on each side of a handshake separately; when the handshake finished on one phone only, or a phone had been reinstalled, every message sealed with that chain was silently unreadable on the other side. Chains are now confirmed by a tiny ping before they are used, so a one-sided handshake can never lose mail. (Also shipped as 0.2.1 internally.)

**Exact "what do you have that I don't?"** Two phones exchange a 3 KB sketch that reveals precisely which bundles differ, so each offers exactly what the other lacks, in priority order, in milliseconds. The old Bloom filters remain as the fallback.

**Photos that finish from any enough pieces.** Senders add about 30 % repair pieces; a receiver completes a photo from any K independent pieces that reach it, from any relays, instead of waiting for one specific missing slice.

**Fast Wi-Fi links (beta).** On phones that support Wi-Fi Aware, Farhop can open direct Wi-Fi-speed links with no prompts and no hotspot, alongside Bluetooth. Settings → Advanced.

**Give Farhop to a phone nearby.** Your phone becomes a hotspot and serves the app to any phone that joins: no internet, no app store. Settings.

**Offline map.** Import an .mbtiles vector map pack and see roads, water and terrain with everyone's position on it; without a pack, a plain grid still shows where everyone is. Radar → map icon.

**Trip packs.** One QR configures a whole team at the trailhead: channels with passphrases, groups with member keys, who to star, and field settings. Settings → Trip pack; teammates scan it from Add a friend.

Phones on 0.1.0 cannot link to 0.2.x/0.3.0; 0.2.x and 0.3.0 interoperate.
