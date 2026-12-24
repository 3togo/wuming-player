# Software AC-3 on the Q601B

The Q601B (`SkyworthDigitalRT` / `cupid-p2`) advertises direct AC-3 output and
repeatedly underruns on that path. The player uses the audio decoder for AC-3
only on this model. It sends stereo PCM through the normal Media3 sink and
keeps the existing video renderer and audio handling for other formats.

The Java decoder and JNI adapter are adapted from the
[Media3 1.11.1 FFmpeg extension](https://github.com/androidx/media/tree/1.11.1/libraries/decoder_ffmpeg).
The project-local Java package prevents Media3 from automatically registering
the extension on other Android devices. The native adapter downmixes decoded
samples to stereo and reports that channel count to the renderer.

Gradle builds the library for the selected Android ABI with the Android NDK,
Make, and a SHA-256-pinned FFmpeg source archive. FFmpeg is configured for AC-3
decoding and resampling. A first build downloads the source into the build
user's cache. Subsequent builds can reuse the verified archive. The APK
includes both upstream license notices and the source URL.
