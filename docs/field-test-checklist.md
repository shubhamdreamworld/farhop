# Field test checklist (three phones)

Do these in order on three phones with the same Farhop version. T = the tablet on USB (its log is being read), P1 and P2 = the other two. Expected results are in italics; if one fails, note the step number.

## 1. Link
1. On all three: Settings → *Mesh on*; on P1 and P2 turn on **Let new people find me** (People tab). *People on T shows P1 and P2 under "Connected now" within 10 s.*
2. Field tab on T: *header says "2 in range".*

## 2. Friends
3. On T, People → P1 row → **Add friend**. *P1 gets a notification "Friend request" with Accept.*
4. On P1 tap **Accept** on the notification. *T shows "You're now friends"; both Chats lists show each other without "Waiting".*
5. Same with P2, but accept from P2's Chats list (Accept button on the request row).

## 3. Text
6. T → P1: send "one". *Arrives within 2 s; T's bubble shows the tick, then "Delivered" with a hop count of 0.*
7. P1 → T: reply with an emoji and a long line. *Arrives; emoji renders.*
8. Put P2 in flight mode for 10 s, send T → P2 "two", turn flight mode off. *"two" arrives after P2 relinks (within 30 s).*

## 4. Photos and voice
9. T → P1: attach → Photo from gallery. *Thumbnail at once on P1, full photo when the ring completes; tap opens it.*
10. P1 → T: tap the microphone, speak 5 s, tap again. *T shows a voice note; tap plays it. Star P1 on its contact page and send another: it plays by itself.*
11. T → P1: Record a short clip (≤ 15 s). *Arrives while linked; opens and plays.*

## 5. Talk
12. Talk tab on T: pick P1, hold the big button, speak. *P1 hears it live; "LISTENING" on P1.*
13. Field tab: hold **Hold to talk**. *If it bounces back, the button shows why (no channel picked / nobody in range / microphone).*

## 6. Groups and channels
14. Chats → + → Create group with P1 and P2; send "hi all". *Both receive; both can reply.*
15. Chats → Rooms → + Join a room: basecamp / sunrise / 24 h on all three. *Messages in the room appear on all three.*

## 7. Radar, pins, SOS
16. Radar on T: allow location, switch on **Share my position**. *Within 3 min P1's radar lists T with a distance.*
17. T → Drop a pin "Meet here" to all friends. *P1 and P2 get "Pin from …"; the radar lists it.*
18. SOS on P1 (hold 2 s on the Field tab, then SEND SOS NOW). *T and P2 sound the alarm within 10 s, even on silent; T's SOS list shows P1 with battery and, after a GPS fix, a distance. Tap "I'm OK" on P1: T shows "all clear".*

## 8. Delete, block, lock
19. Long-press a message on T → Delete for everyone. *Gone on P1 too.*
20. Lock T (Settings → Lock now): *messages still arrive (badge) while locked; unlock shows them.*
21. Block P2 on T, send from P2. *Nothing arrives on T; unblock restores.*

## 9. Give the app
22. Settings → Give Farhop to a phone nearby. *A hotspot opens; the other phone can open the address and download Farhop.apk.*
