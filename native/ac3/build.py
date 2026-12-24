#!/usr/bin/env python3
"""Build the Android stereo AC-3 renderer against a pinned, decode-only FFmpeg."""
import argparse
import hashlib
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tarfile
import tempfile
from urllib.request import urlopen

VERSION = '6.1.7'
ARCHIVE = f'ffmpeg-{VERSION}.tar.xz'
SHA256 = 'bda602e66efa78163a8c6d3280b984f75e680d6fe4d521761fa8d72c816e2e08'
SOURCE = f'https://ffmpeg.org/releases/{ARCHIVE}'
NDK = '29.0.14206865'
ABIS = {
    'armeabi_v7a': ('armeabi-v7a', 'arm', 'armv7a-linux-androideabi'),
    'arm64_v8a': ('arm64-v8a', 'aarch64', 'aarch64-linux-android'),
}
ROOT = Path(__file__).resolve().parent


def verify(path):
    with path.open('rb') as stream:
        if hashlib.file_digest(stream, 'sha256').hexdigest() != SHA256:
            raise ValueError(f'FFmpeg source checksum mismatch: {path}')


def source_archive():
    cache = Path(os.environ.get('XDG_CACHE_HOME', Path.home() / '.cache')) / 'wuming-ac3-build'
    cache.mkdir(parents=True, exist_ok=True)
    archive = cache / ARCHIVE
    if not archive.is_file():
        with tempfile.TemporaryDirectory(dir=cache) as scratch:
            downloaded = Path(scratch) / ARCHIVE
            with urlopen(SOURCE, timeout=60) as response, downloaded.open('wb') as output:
                shutil.copyfileobj(response, output)
            verify(downloaded)
            downloaded.replace(archive)
    verify(archive)
    return archive


def build(abi, sdk, output):
    android_abi, arch, triple = ABIS[abi]
    toolchains = sdk / 'ndk' / NDK / 'toolchains' / 'llvm' / 'prebuilt'
    host = {'Linux': 'linux-x86_64', 'Darwin': 'darwin-x86_64'}.get(platform.system())
    if host is None or not (toolchains / host).is_dir():
        raise ValueError(f'Required Android NDK {NDK} is unavailable at {toolchains}')
    tools = toolchains / host / 'bin'
    compiler = tools / f'{triple}26-clang'

    with tempfile.TemporaryDirectory(prefix='wuming-ac3-') as scratch:
        temporary = Path(scratch)
        with tarfile.open(source_archive(), 'r:xz') as source:
            source.extractall(temporary, filter='data')
        ffmpeg = temporary / f'ffmpeg-{VERSION}'
        subprocess.run([
            str(ffmpeg / 'configure'), '--target-os=android', '--enable-cross-compile',
            f'--arch={arch}', f'--cc={compiler}', f'--ld={compiler}',
            f'--ar={tools / "llvm-ar"}', f'--ranlib={tools / "llvm-ranlib"}',
            f'--nm={tools / "llvm-nm"}', f'--strip={tools / "llvm-strip"}',
            '--enable-pic', '--enable-small', '--disable-shared', '--enable-static',
            '--disable-everything', '--enable-decoder=ac3', '--enable-swresample',
            '--disable-avformat', '--disable-avdevice', '--disable-avfilter', '--disable-swscale',
            '--disable-programs', '--disable-doc', '--disable-network', '--disable-autodetect',
            '--disable-symver',
        ], cwd=ffmpeg, check=True)
        subprocess.run(['make', '-j', str(min(8, os.cpu_count() or 1))], cwd=ffmpeg, check=True)
        native = output / 'jniLibs' / android_abi
        native.mkdir(parents=True, exist_ok=True)
        library = temporary / 'libwuming_ac3.so'
        subprocess.run([
            str(compiler) + '++', '-std=c++17', '-O2', '-shared', '-fPIC',
            '-fvisibility=hidden', '-static-libstdc++', f'-I{ffmpeg}',
            str(ROOT / 'ffmpeg_jni.cc'), f'-L{ffmpeg / "libavcodec"}',
            f'-L{ffmpeg / "libswresample"}', f'-L{ffmpeg / "libavutil"}',
            '-lavcodec', '-lswresample', '-lavutil', '-llog', '-lm',
            '-Wl,--exclude-libs,ALL,--no-undefined,-z,max-page-size=16384',
            '-o', str(library),
        ], check=True)
        subprocess.run([str(tools / 'llvm-strip'), '--strip-unneeded', str(library)], check=True)
        shutil.copy2(library, native / library.name)
        notices = output / 'assets' / 'third-party' / 'ac3-decoder'
        notices.mkdir(parents=True, exist_ok=True)
        for license_file in ('COPYING.LGPLv2.1', 'COPYING.LGPLv3'):
            shutil.copy2(ffmpeg / license_file, notices / license_file)
        shutil.copy2(ROOT / 'LICENSE-androidx.txt', notices)
        (notices / 'SOURCE.txt').write_text(
            f'FFmpeg {VERSION}\n{SOURCE}\nSHA-256 {SHA256}\n'
            'Media3 1.11.1 audio decoder extension, adapted for stereo AC-3 output.\n'
            'https://github.com/androidx/media/tree/1.11.1/libraries/decoder_ffmpeg\n',
            encoding='utf-8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('abi', choices=ABIS)
    parser.add_argument('sdk', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    build(args.abi, args.sdk, args.output)
