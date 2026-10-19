## Farhop 0.2.1 — messages that never get stuck

**Fixed: messages sometimes never arrived.** A forward-secret key chain is created on each side of a handshake separately; when the handshake finished on one phone only, or a phone had been reinstalled, every message sealed with that chain was silently unreadable on the other side. Chains are now confirmed by a tiny ping before they are used, so a one-sided handshake can never lose mail.

**Exact "what do you have that I don't?"** Two phones now exchange a 1.5 KB sketch that reveals precisely which bundles differ, so each offers exactly what the other lacks, in priority order, in milliseconds. The old Bloom filters remain as the fallback for very different phones and older versions.

**Photos that finish from any enough pieces.** Senders add about 30 % repair pieces; a receiver completes a photo from any K independent pieces that reach it, from any relays, instead of waiting for one specific missing slice.

Also: delivered messages show their hop count; SOS, radar, channels and voice notes from 0.2.0 are unchanged.

Phones on 0.1.0 cannot link to 0.2.x; 0.2.0 and 0.2.1 interoperate (the new features degrade gracefully).
