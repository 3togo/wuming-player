# Multi-block insertion regression

Sanitized duration/discontinuity metadata from the Tokyo Taxi stream reported on
2026-12-02. All segment URLs and query parameters are replaced by numbered fixture
names. No media pictures, provider code, credentials or signed locators are stored.

The original 1,572 segments total 6,289.742 seconds. The three reported insertions
occupy indices 74–78 (299.223–318.289 seconds), 379–382
(1515.810–1533.276 seconds), and 923–927 (3692.774–3711.840 seconds).
Each insertion crosses an internal discontinuity. Decoded frames confirm gambling
advertising; FFprobe video start timestamps and dimensions are recorded for every
insertion segment and its immediately preceding/following programme segment.
The surrounding programme resumes exactly where it left off, excluding the ad.

The test replays the complete sanitized playlist through the shared engine and
its 24-request limit. Unknown fixture probes return no evidence. All 14 confirmed
insertion segments must be removed, preserving the other 1,558 URIs in order.
This offline metadata regression does not establish current device installation,
network-probe availability or live playback validation.
