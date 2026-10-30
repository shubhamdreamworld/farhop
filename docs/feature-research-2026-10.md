# Farhop: feature research, October 2026

**Goal:** find the best and the most underrated features for Farhop, starting from:
- the brainstorm lists (locating people, sensing people, federated learning, rogue-AP detection);
- the tiered-intelligence idea;
- the research-gap list.

**The test applied to every idea:** can it ship on an ordinary, unrooted Android 10+ phone, and does it help people who have no network?

Farhop already has: E2E text, push-to-talk walkie, photos, voice notes, rooms and groups, SOS, radar and offline map, trip packs, app sharing over a hotspot, spray-and-wait routing, private rotating presence tags, PQ and forward-secret crypto, and on-device speech-to-text (Android 13+).

---

## Verdict on the brainstorm lists

| Idea | Stock Android? | Verdict |
|---|---|---|
| Which floor you're on | Yes, if the phone has a barometer (most mid/high-end; many budget phones don't) | **Build it, as *relative* floor between mesh peers.** One phone alone is ±1 floor (HVAC, weather). A second phone in the same building cancels most of that ([KAIST](https://dspace.kaist.ac.kr/handle/10203/238427), [MSR](https://microsoft.com/en-us/research/wp-content/uploads/2016/02/hotmobile14b.pdf)). Mesh peers *are* that reference. |
| Direction and distance to a friend | Yes, in layers | **Build it** (see #4 below). Bluetooth signal strength gives a rough distance on every phone. Wi-Fi RTT is 1–2 m on phones that support it ([Android docs](https://developer.android.com/develop/connectivity/wifi/wifi-rtt)). Bluetooth Channel Sounding needs Android 16 plus new chips; Pixel 10 is the first phone known to support it ([Silicon Labs](https://www.silabs.com/documents/login/presentations/tech-talks-bluetooth-channel-sounding-performance-and-applications.pdf)). Speaker-to-microphone sound ranging gives about 1 cm on *any* phone ([BeepBeep](https://www.cs.purdue.edu/homes/chunyi/pubs/sensys106-beepbeep.pdf)). |
| Your own position indoors without GPS | Partly | Step counting plus compass, starting from the last GPS fix: good for "retrace my route to the exit" over a few hundred metres, then it drifts. Peers that do have a GPS fix (near windows or doors) can act as anchors. |
| Find lost earbuds | Partly | A "warmer/colder" Bluetooth scanner works, but most earbuds stop advertising while they're connected or in their case. It's a nice small tool. The bigger idea is #1 below. |
| Is anyone in the room / how many / walking, falling / through walls / gestures / heart rate (all over Wi-Fi) | **No.** These need raw Wi-Fi channel data (CSI): root and Nexmon firmware on specific chips. Signal strength alone works only in controlled labs with many detectors ([arXiv 2308.06773](https://arxiv.org/abs/2308.06773v1)). | Not shippable. A research-bench topic only. |
| Breathing and sleep, without contact | **Yes, by sound instead of Wi-Fi.** The phone's speaker sends 18–20 kHz sound and the microphone measures the echo (sonar) ([UW ApneaApp](https://homes.cs.washington.edu/~gshyam/Papers/apneaapp.pdf)); one such app has FDA clearance ([Fierce Biotech](https://www.fiercebiotech.com/medtech/hear-hear-sound-life-sciences-wins-fda-ok-for-app-uses-sonar-to-measure-breathing)). | Possible, but only for the phone's own consenting user (for example a breathing alarm in a tent). Lower priority. |
| Guess what someone is typing | — | **Will not build.** Covert surveillance of a non-consenting person. |
| Detect deauth attacks and rogue APs | Mostly no | Stock Android never shows raw Wi-Fi management frames, so deauth floods are invisible. A fake hotspot (evil twin) *can* be spotted from scan data ([FakeAP Detector](https://dspace.nm-aist.ac.tz/handle/20.500.12479/1419)). Better fit: mesh-level threat alerts (#9). |
| Phones learning together (gossip or federated learning) with no server | Yes (small models) | A strong research topic ([gossip convergence under node inaccessibility, 2024](https://arxiv.org/pdf/2401.09498), [Opportunistic FL](https://arxiv.org/pdf/2103.13266)). It needs #8 (a dataset) first. |

**On the tiered "smart node" idea:** routing decisions don't need a ~500 MB model. A per-peer encounter predictor (logistic regression or a tiny GRU over contact history) is a few KB and runs on *every* phone. Keep tiers for heavy jobs only: transcription for Android 10–12 phones, translation, and image captions.

---

## Ranked feature list

Scores: **Impact** (people helped when the network is down) and **Effort** (S/M/L). The underrated picks are the ones other mesh apps don't have.

### 1. Offline "Find My" for people, carried by the mesh — Impact ★★★★★, Effort M — *underrated*
- **What it does.** Every Farhop phone that sees a friend's rotating presence tag records a sighting: time, the finder's last GPS fix, and signal strength.
- **Privacy.** The sighting is sealed to the friend's owner, like Apple's offline finding, and rides the mesh as an ordinary bundle.
- **Result.** "Priya's phone was seen 18 min ago near Gate 3 by a relay."
- **Why now.** Farhop already has private rotating tags and sealed bundles, so this is mostly plumbing.
- **Uses.** Lost children at melas, hikers, and search and rescue (the "lost-person heatmap" from the brainstorm, but real).
- **Guardrails.**
  - Only for friends who have opted in; strangers learn nothing.
  - Sightings are coarse (rounded to about 100 m).
  - Rate limits stop it from becoming a tracker.

### 2. Gateway to SMS and the internet — Impact ★★★★★, Effort M — *underrated, much requested*
- **What it does.** Any Farhop phone that has mobile signal or internet can *optionally* send queued SOS messages, or messages addressed to a phone number, as SMS or e-mail.
- **Demand.** People ask for this on the Meshtastic forum ([thread](https://meshtastic.discourse.group/t/grid-down-bridge-mode-app-accessability/1119)) and student projects keep re-inventing it, but no shipping phone app does it well.
- **Why it matters.** One person on a hill with one bar of signal can reach everyone's family. That includes family members with feature phones, which matters a lot in India.
- **Rules.**
  - Opt-in per gateway phone, with a daily SMS cap and the cost shown.
  - Only SOS messages and messages addressed to a number.
  - The gateway only ever sees what the sender chose to send in the clear (an SMS can't be end-to-end encrypted).
  - Sideloaded builds can use `SEND_SMS`; Play Store builds would need the default-SMS-app route or Intents.

### 3. Fall detection, "man down" and check-in timer leading to automatic SOS — Impact ★★★★, Effort S/M
- **Fall detection.** The accelerometer sees impact, then stillness, then a 30 s countdown, then an SOS over the mesh with position.
- **Check-in timer.** "If I don't check in by 18:00, send an SOS to my trip group."
- **Fit.** Uses existing SOS plumbing and sensors every phone has, and is much safer than the Wi-Fi "did they fall down" idea because it senses the phone's own (consenting) carrier.

### 4. Friend finder: distance, direction and floor — Impact ★★★★, Effort M (layered)
Each layer runs when available, and the best one wins:
1. **Outdoors:** GPS bearing and distance (already on the radar).
2. **Every phone:** Bluetooth signal strength, smoothed (Kalman), giving "about 10–20 m".
   - **Direction by turning:** your body blocks the signal by about 5–10 dB, so the bearing is where the signal is strongest as you turn on the spot (the "Rohan is to your right" feature).
3. **Wi-Fi RTT** over Wi-Fi Aware, on phones that support 802.11mc/az: 1–2 m.
4. **Last few metres:** both phones chirp near-ultrasound (BeepBeep two-way ranging, about 1 cm, inaudible above 17 kHz as in [SonicPACT](https://arxiv.org/pdf/2012.04770)), giving "2.4 m" for the final approach.
5. **Floors:** the barometer difference between the two phones, giving "1 floor up". Skipped on phones without a barometer.

### 5. Voice notes small enough for the mesh — Impact ★★★★, Effort S
- **Change:** Opus at 6–8 kbps (configurable in MediaCodec) instead of about 24 kbps for *voice notes*. Live push-to-talk keeps its quality.
- **Result:** a 60 s note shrinks from about 180 KB to about 50 KB, so it fits multi-hop delay-tolerant delivery over Bluetooth.
- **Background:** `research_notes/low_bitrate_voice.md` already covers this.
- **Status (owner, 30 Oct 2026): Later.** Neither the 6–8 kbps Opus notes nor the Codec2 (700 bps–3.2 kbps) voice path over BLE L2CAP from the research notes is in scope now. Nothing is being built; push-to-talk stays Opus ~24 kbps. Revisit after the routing papers.
- **Optional:** a smart node in range transcribes notes for Android 10–12 phones (the "transcription as a mesh service" idea).

### 6. Offline translation of messages — Impact ★★★, Effort S
- **How:** Google's ML Kit on-device translation (one roughly 30 MB pack per language, runs offline, free) offers "Translate" on any message.
- **Why:** far lighter than bundling NLLB (about 150 MB or more).
- **Caveat:** check the language list. Hindi, Bengali, Marathi, Tamil, Telugu, Gujarati, Kannada and Urdu are covered; verify Punjabi before promising it.

### 7. Crowd density warning — Impact ★★★, Effort S/M — *underrated (festivals, melas)*
- **What it does:** counts distinct nearby Bluetooth advertisers over time and shares the count over the mesh, so a group can see "very crowded at the east gate".
- **Privacy:** anonymous by design. Rotating addresses mean it's an estimate, not tracking, and it must be shown as approximate.

### 8. Research mode: an opt-in encounter dataset — Impact (science) ★★★★★, Effort S — *the enabler for the papers*
- **What it logs** (opt-in, exportable from Settings): encounters, link durations, signal strength, bundle hand-offs, delivery delays, battery, plus coarse location only if the user chooses.
- **What it's for:**
  - It is research gap #5 (no real phone-mesh dataset exists).
  - It's the training and evaluation data for paper #1 (learned routing on real phones).
  - It's the base for gossip learning (#15).
- **Privacy:** pseudonymous per-study IDs, and nothing leaves the phone except by manual export.

### 9. Mesh threat alerts — Impact ★★★, Effort M
- **What it detects** (symptoms visible without root):
  - many new identities appearing at once (Sybil);
  - a relay that accepts bundles but never forwards them (black hole: delivery receipts reveal it);
  - replayed or flood traffic;
  - every link dropping at once while scans still see devices (possible jamming).
- **How:** gossip signed warnings, and use them to lower relay trust (Farhop already tiers budgets by trust).
- **Bonus:** evil-twin warnings for nearby hotspots are a small add-on.

### 10. Learned routing that runs on every phone — Impact ★★★★, Effort M — *paper #1*
- **Step 1:** finish PRoPHET (already on the roadmap).
- **Step 2:** add a tiny per-peer "will I meet the destination soon?" predictor trained on the phone's own encounter history.
- **Step 3:** run A/B tests against spray-and-wait on real phones, using the #8 data and the existing two-phone and field-test harness.
- **Either result is a paper:** "the gains hold up on real phones" or "the gains don't survive real phones, and here's why".

---

## Not recommended (and why)

- **Wi-Fi sensing of people:** presence, counting, through-wall sensing, gestures and vital signs over Wi-Fi. Not possible on stock phones (needs CSI). It would also mean sensing bystanders who haven't agreed.
- **Keystroke inference:** surveillance; excluded.
- **Detecting deauth frames:** Android doesn't expose those frames.
- **A 500 MB "intelligence pack" just for routing:** a few-KB model does the job on every phone.

## Suggested order

1. Quick wins (about 1–2 weeks each): #5 small voice notes, #3 fall detection and check-in, #6 translation, #8 research mode.
2. Next: #1 offline Find My and #2 SMS/internet gateway (the biggest user value; nobody else has them).
3. Then: #4 friend finder layers, #7 crowd density, #9 threat alerts.
4. The research track runs alongside: #8, then #10 (paper #1), then gossip learning (#15).

---

## ML and RL models for Farhop

**Principle:** small models that run on every phone. They are trained offline (in a simulator plus real Farhop traces) and adapt on the device. Heuristics stay as the safety net: never exceed the copy budget, always respect expiry, and never drop an SOS.

| # | Problem | Model | Size | Trained where | Value |
|---|---|---|---|---|---|
| A | **Will I meet X soon?** (contact prediction) | Logistic regression, then gradient-boosted trees or a tiny GRU over per-peer encounter history (time-of-day pattern, gaps since last meeting, how long meetings last) | KB | On the phone, on the owner's own history; nothing leaves the phone | ★★★★★. Feeds routing (better PRoPHET probabilities) and Find My |
| B | **Hand this bundle over, and how many copies?** (routing) | Contextual bandit (LinUCB or Thompson) first, then tabular Q-learning, then a small DQN/PPO policy | 1–50 KB | Offline in the ONE simulator plus research-mode traces, then fine-tuned on the phone | ★★★★★. Paper #1 |
| C | **How often should I scan?** (battery) | Contextual bandit over scan intervals; reward = useful new encounters per mAh | KB | On the phone | ★★★★. Underrated and easy to measure |
| D | **Which radio for this transfer?** | Bandit or regression on bundle size, signal strength and link type to predict transfer success and time | KB | On the phone | ★★★ |
| E | **Misbehaving peers** (black holes, Sybils, floods) | Unsupervised: isolation forest or a tiny autoencoder over per-peer behaviour counters | KB | On the phone, alerts gossiped | ★★★ |
| F | **Fall detection** | 1D CNN on accelerometer windows, trained on public datasets (SisFall, MobiFall) | ~50–200 KB (LiteRT) | Offline | ★★★★ |
| G | **SOS and message triage** | Tiny text classifier (keyword features plus logistic regression, or a LiteRT text model) | 0.1–5 MB | Offline | ★★★. Raises priority only; never suppresses |
| H | **Speech to text on old phones** | Whisper-tiny on "smart nodes" | 40–75 MB | Offline | ★★★. The only real reason for tiers |
| I | **Learning together** (gossip learning) | Average the weights of A or B when two phones meet (gossip SGD); updates of 10–50 KB fit in a bundle | — | Across the mesh, no server | ★★★★★. Paper #15 |

### RL formulation for routing (B)

- **Decision point.** At each encounter, for each held bundle, the phone chooses an *action*: keep it, hand over 1 copy, hand over half the copy budget, or hand over all copies.
- **State.** For the bundle and the peer:
  - the peer's predicted chance of meeting the destination (from A, and the PRoPHET probability);
  - time since the peer last met the destination;
  - the peer's battery and free storage;
  - the bundle's time to expiry, copies left and hop count;
  - the link (BLE or Wi-Fi, signal strength) and the number of nearby phones;
  - time of day.
- **Reward.**
  - +1 when the recipient's signed delivery receipt arrives. Credit flows back to earlier decisions through eligibility traces; the receipt should carry hop IDs.
  - −c for every transmission (energy and airtime).
  - −p when the bundle expires undelivered.
- **Multi-agent and decentralised.** Every phone runs the same small policy.
- **Guardrails.**
  - Peer-reported features are signed and capped (a liar can't attract all traffic).
  - Spray-and-wait's limits still apply.
  - Fall back to the heuristic whenever the model isn't confident.

### Literature position

Q-learning DTN routers exist, all tested only in simulation:
- QFR: tabular Q-learning in the ONE simulator; beats Epidemic and PRoPHETv2 ([CommIT](https://journal.binus.ac.id/index.php/commit/article/view/13877));
- CARL-DTN: Q-learning plus fuzzy logic ([arXiv 2105.00544](https://export.arxiv.org/abs/2105.00544));
- Q-Lambda relay selection ([Sensors 2023](https://www.ncbi.nlm.nih.gov/pmc/articles/PMC10346703/)).

I found no 2024–25 *deep* RL router evaluated in ONE, and **no RL router at all evaluated on real phones**. That is Farhop's opening.

### Evaluation

- **Metrics:** delivery ratio, median and 90th-percentile delay, transmissions per delivered bundle, energy per delivered KB.
- **Baselines:** Epidemic, Spray-and-Wait (current Farhop), PRoPHET, MaxProp, plus QFR and CARL-DTN as the RL baselines.

### Risks

- **Cold start:** few users and little history. Mitigate by starting from the heuristic, using bandits that learn from few samples, and bootstrapping from the simulator.
- **Delayed and sparse rewards:** receipts can arrive hours later.
- **Changing behaviour:** routines shift over time.
- **Adversarial peers:** see the guardrails above.

### Order

1. Research-mode logging (#8).
2. A (contact predictor) plus C (scan bandit). Both ship as plain Kotlin, no ML framework.
3. B as a bandit, behind an A/B switch, compared on real phones.
4. Offline deep RL in ONE with real traces, shipped as a LiteRT policy.
5. I: gossip learning of A and B across the mesh.

---

## Literature map: what has been built, the gaps it leaves, and the Farhop feature that fills each gap

(Searched October 2026. Several findings come from abstracts; read the full papers before citing numbers.)

| Area | Built and tested | What they found | Gap left open | Farhop feature |
|---|---|---|---|---|
| **Phone mesh field trials** | TU Darmstadt, CHANTS '18: a scripted disaster with 125 participants carrying phones on pure ad hoc networking ([arXiv 1808.04684](https://arxiv.org/pdf/1808.04684)) | About 20% of messages were delivered directly; delivery depended on **group mobility** (people moved in groups) | One trace from 2018, before MAC randomisation and Wi-Fi Aware; no learned routing | **Research mode** (#8), exporting in the ONE simulator's trace format so others can reuse it: the first modern phone-mesh dataset. Plus **group-aware routing** (below) |
| **Social and community routing** | BUBBLE Rap and community-based DTN routers (simulation on old traces) | Communities predict who meets whom | Nobody uses *declared* groups from a real app | **Group-aware routing:** Farhop's trip packs and groups give each phone free community labels; prefer relays from the destination's group |
| **Contact prediction** | CNN/RNN link prediction on ITC and Infocom06 traces, AUC ≈ 0.98 ([SBC](https://sol.sbc.org.br/index.php/wtf/article/view/29767)); DHEP, recurrent nets on Wi-Fi histories ([Ulsan](https://oak.ulsan.ac.kr/handle/2021.oak/14643)); Bluetooth traces from Android phones ([UTA thesis](https://mavmatrix.uta.edu/cse_theses/307)) | Contacts are quite predictable from history | All offline, on traces 15+ years old; **none on the phone** | **On-device contact predictor** (model A) |
| **Neighbour discovery and energy** | Adaptive BLE scanning, not learned: about 50% savings ([HAL](https://hal.univ-lille.fr/IEMN/hal-04684912v1)), sDiscovery ([NTUST](https://faculty.csie.ntust.edu.tw/~smcheng/papers/C34_1711_Energy-Efficient%20BLE%20Device%20Discovery%20for%20Internet%20of%20Things.pdf)); RL wake scheduling for sensors ([DCOSS '08](https://mobile-systems.cl.cam.ac.uk/papers/dcoss08.pdf)) | Adapting the scan schedule saves a lot of energy | **No learned (RL or bandit) BLE discovery on smartphones** | **Bandit-tuned duty cycle** (model C): quick to build, quick short paper |
| **RL routing** | QFR ([CommIT](https://journal.binus.ac.id/index.php/commit/article/view/13877)), CARL-DTN ([arXiv](https://export.arxiv.org/abs/2105.00544)), Q-Lambda ([Sensors](https://www.ncbi.nlm.nih.gov/pmc/articles/PMC10346703/)) | Beat Epidemic and PRoPHET in simulation | **No real-phone RL router**; little deep RL | **RL routing** (model B), paper #1 |
| **Distance from Bluetooth signal strength** | Exposure-notification studies ([NIST](https://nvlpubs.nist.gov/nistpubs/jres/126/jres.126.043.pdf), [MIT LL](https://www.ll.mit.edu/sites/default/files/publication/doc/covid-19-exposure-notification-simulated-real-world-schiefelbein-acta-3.pdf), [sensor fusion](https://arxiv.org/pdf/2009.04991)) | Signal strength is a noisy distance estimate; how the phone is held and carried dominates; per-model calibration is incomplete | Calibration is centralised and static | **Self-calibrating proximity:** outdoors, phone pairs learn a per-model offset from GPS distance versus signal strength, then share the calibration table over the mesh. Fuse with motion sensors. Feeds the friend finder (#4) |
| **Shared inference between devices** | CoEdge ([arXiv](https://arxiv.org/pdf/2012.03257)), Edgent ([arXiv](https://arxiv.org/pdf/1806.07840)) | Splitting a model across devices saves energy | Assumes **stable links**; nothing over intermittent phone-to-phone mesh | **Tiered inference as a mesh service** (tiers A/B/C) |
| **Gossip and federated learning** | Gossip under node inaccessibility ([arXiv 2401.09498](https://arxiv.org/pdf/2401.09498)), "Upsides of Turbulence" ([UniTo](https://iris.unito.it/handle/2318/2077264)), Opportunistic FL ([arXiv 2103.13266](https://arxiv.org/pdf/2103.13266)) | Gossip learning is robust to mobility | Simulation only; no phone-mesh deployment | **Gossip learning** of models A and B (#15) |
| **Wi-Fi Aware (NAN)** | Protocol design in simulation ([Camps-Mur '15](https://recercat.cat/handle/2072/355151)); Wi-Fi vs Bluetooth power ([Friedman et al.](https://cris.iucc.ac.il/en/publications/on-power-and-throughput-tradeoffs-of-wifi-and-bluetooth-in-smartp-4/)) | — | **No Android measurement study of Wi-Fi Aware** (throughput, latency, energy) | **Wi-Fi Aware transport** (already on the roadmap as a raw transport), plus a measurement short paper |
| **Security of mesh messengers** | Breaking Bridgefy (CT-RSA '21, [ePrint](https://eprint.iacr.org/2021/214)); and again after it adopted libsignal ([USENIX Sec '22](https://www.usenix.org/conference/usenixsecurity22/presentation/albrecht)) | Plaintext user IDs (tracking), no authentication, payloads forwarded before parsing (crash attacks) | Few messengers are checked against these attack classes | **"Bridgefy attacks vs Farhop" self-audit:** Farhop's rotating tags, authentication and sealed bundles already address most of them. Add **size and parse checks before forwarding** and **fuzz testing**. Publish it as a credibility document |
| **Disaster deployments** | Serval Mesh: Haiti origins, Vanuatu pilot with Mesh Extenders ([Flinders](https://www.flinders.edu.au/about/making-a-difference/serval-project)) | Cheap fixed relays extend phone meshes | Phone apps rarely work with cheap long-range radios | **Meshtastic/LoRa bridge:** pair a ~₹1,500 LoRa node over BLE as a Farhop transport for kilometre-range hops |

### Best features after the literature review (combined ranking)

**Build for users:**
1. Offline Find My via mesh sightings.
2. SMS/internet gateway.
3. Fall detection and check-in timer.
4. Low-bitrate voice notes.
5. Friend finder with self-calibrating proximity.
6. Group-aware routing (uses trip packs; cheap, and backed by the literature).
7. Meshtastic/LoRa bridge.

**Research (in this order):**
1. Research mode, exporting in the ONE simulator's format: the dataset gap.
2. Bandit-tuned scanning: the energy paper, the fastest one.
3. On-device contact predictor.
4. RL routing on real phones: paper #1.
5. Tiered inference as a mesh service.
6. Gossip learning: paper #15.
7. Wi-Fi Aware measurement.

**Credibility:** a "Bridgefy attacks vs Farhop" audit, plus fuzz testing.
