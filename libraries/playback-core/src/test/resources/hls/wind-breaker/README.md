# Short insertion with a different resolution

Captured from Wind Breaker season 2, episode 1 after a report of recurring
advertising on 2026-12-03. The playlist retains the measured durations and
boundaries; every media locator is replaced with an ordinal fixture name.
No network locations, signed queries, headers, provider configuration or media
bytes are included.

The programme is 1280×720. Segments 74–78 form a 19.066-second 1920×1080
insertion split across two discontinuity blocks. Their video PTS starts at
1.466667 seconds and remains continuous. The programme resumes at 297.821133
seconds, matching segment 73's PTS plus its duration within the existing tolerance.
The preceding programme block is 55.305 seconds, below the long-resolution
pass's 60-second minimum. The former short pass rejected the insertion solely
because its resolution differed from the programme.

`probes.json` contains numeric results from the shared portable TS parser on
bounded 64 KiB prefixes, cross-checked with FFprobe. The complete pipeline test
must remove exactly segments 74–78 and retain all other 360 segment references
in order within its existing 24-probe budget. Additional captured programme
samples provide context; unrecorded probes remain unavailable rather than being
invented. This fixture is offline regression evidence, not a TV playback result.
