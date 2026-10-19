# Exact reconciliation and rateless media (protocol v2.1)

Two phones that meet for a few seconds on a trail cannot afford to list every
bundle they hold, and a photo that arrives in slices cannot afford to wait for
the one slice some relay never carried. This note explains the two mechanisms
that fix that, in plain words. Code: `protocol/Sketch.kt`, `protocol/Fountain.kt`,
`mesh/MeshEngine.kt` (sendSummary / exactOffers / pushBundles / tryAssemble).

## 1. "What do you have that I don't?" in one small packet

Before this, each SUMMARY carried two Bloom filters. A Bloom filter can only
answer "might you have X?", lies a few percent of the time, and cannot say
which bundles differ without a full list.

Now each SUMMARY also carries a **sketch**: an invertible Bloom lookup table
with 128 cells, 3,072 bytes, fixed size whatever the number of bundles. Every
bundle id the phone holds (or has already delivered) is folded into four
cells: a counter goes up, the id is XOR-ed in, a 32-bit check hash is XOR-ed
in.

When the peer's sketch arrives, we subtract it from our own, cell by cell.
Everything both sides hold cancels out exactly. What is left describes only
the *difference*. Any cell whose counter is ±1 and whose check hash matches
its id is "pure": it names one id that only one side has. We take that id out
of its other three cells, which can make those pure too, and keep peeling.

The result is the exact list of ids we hold that the peer lacks (we offer
those, in priority order) and ids the peer holds that we lack (the peer
offers those). No false positives, no missed bundles. It takes milliseconds.

The sketch can describe a difference of roughly 80 ids. If the two phones
differ by more than that (first meeting of two full phones), peeling stalls;
the sketch says "undecodable" and the engine falls back to the Bloom filters,
exactly as before. The next SUMMARY, after that exchange, usually decodes.

Phones on older versions send no sketch and are served by the Bloom path.

## 2. Media that finishes from "any enough" slices

A photo or clip is split into K slices of 15 KB. Before, the receiver needed
each specific slice. Through the mesh, slices take different roads and spray
budgets run out, so one missing slice could stall a photo forever.

Now the sender also emits **repair symbols**: about 30 % extra, each a random
combination of all K slices over the finite field GF(256). A repair symbol
carries only a 32-bit seed; both sides derive its coefficient vector from the
seed, so it costs no more than a plain slice.

The receiver keeps every slice and repair symbol it gets and tries to solve
the system by Gaussian elimination, in arrival order, from any relays. The
first K slices are the plain ones (unit vectors), so if they all arrive the
solve is trivial. If some are missing, repair symbols fill the gaps: any K
independent symbols reconstruct the file. The SHA-256 in the META is checked
before anything is shown, as before.

Clips go only over a direct link and get no repair symbols. Old receivers
ignore symbols with an index beyond K and still complete from the plain
slices.

## Also in this change: chains are confirmed before use

A forward-secret chain is created on each side of a handshake independently.
If the handshake completed on one side only, or one phone was reinstalled,
messages sealed with that chain were silently unopenable. Chains are now
*confirmed* before they are used for sealing: right after a handshake each
side sends a tiny CHAIN_PING sealed with the new chain; opening it proves the
sender holds the chain, and the ACK proves it the other way. Until then,
messages are sealed without the chain (still end-to-end and post-quantum).
Any opened chained bundle, or any ACK of one we sealed, also confirms.
