#!/usr/bin/env python3
"""Validate APKs and publish immutable testing releases, then advance the update channels."""
import argparse
import base64
import copy
from concurrent.futures import ThreadPoolExecutor, as_completed
import hashlib
import json
import runpy
import os
from pathlib import Path
import re
import subprocess
import sys
import shutil
import tempfile
import time
import fcntl

ROOT = Path(__file__).resolve().parent.parent
MODES = ('mobile', 'leanback', 'leanback_lite')
ABIS = ('arm64_v8a', 'armeabi_v7a')
LEGACY_PACKAGE = 'com.wuming.android.tv.privateedition'
PUBLIC_REPOSITORIES = ('3togo/wuming-player', '3togo/TV-updates')
PACKAGE = runpy.run_path(str(ROOT / 'scripts/edition-config.py'))['application_id'](ROOT)


def run(*args, **kwargs):
    return subprocess.run(args, check=True, text=True, capture_output=True, **kwargs).stdout.strip()


def version_stamp(root):
    """Return the 12-char version stamp: YYYYMMDD (8) + first 4 chars of commit hash."""
    date = run('git', '-C', str(root), 'show', '-s', '--format=%cd', '--date=format:%Y%m%d', 'HEAD')
    full = run('git', '-C', str(root), 'rev-parse', 'HEAD')
    return date + full[:4]


def api(path, data=None):
    args = ['gh', 'api', path]
    if data is not None:
        args += ['--method', 'POST', '--input', '-']
    output = run(*args, input=json.dumps(data) if data is not None else None)
    return json.loads(output) if output else None


def build_tools():
    sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
    if not sdk:
        local = ROOT / 'local.properties'
        for line in local.read_text().splitlines() if local.exists() else []:
            if line.startswith('sdk.dir='):
                sdk = line.split('=', 1)[1]
    if not sdk:
        raise ValueError('Set ANDROID_HOME to the Android SDK')
    folders = sorted((Path(sdk) / 'build-tools').iterdir(), key=lambda p: tuple(int(v) for v in re.findall(r'\d+', p.name)))
    return next(p for p in reversed(folders) if (p / 'apksigner').is_file() and (p / 'aapt2').is_file())


def inspect(apk, tools, expected_certificate, package_name=PACKAGE):
    signature = run(str(tools / 'apksigner'), 'verify', '--print-certs', str(apk))
    certificates = {value.lower() for value in re.findall(r'certificate SHA-256 digest: ([0-9a-fA-F]+)', signature)}
    if certificates != {expected_certificate}:
        raise ValueError(f'{apk.name}: signing certificate differs from the project identity')
    info = run(str(tools / 'aapt2'), 'dump', 'badging', str(apk))
    package = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", info)
    if not package or package[1] != package_name:
        raise ValueError(f'{apk.name}: unexpected application ID')
    return int(package[2]), package[3], 'application-debuggable' in info


def checksum(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def prepare(root=ROOT, selected_channels=('debug', 'release'), modes=MODES, build_identity=None, include_legacy=False):
    policy = json.loads((root / 'updates.json').read_text())
    if run('git', '-C', str(root), 'status', '--porcelain'):
        print('Note: checkout has local changes; validating the built APKs directly.', file=sys.stderr)
    if build_identity is not None:
        if build_identity['versionCode'] != policy['versionCode']:
            raise ValueError('Recorded build version differs from updates.json')
        commit, stamp = build_identity['commit'], build_identity['stamp']
        if not re.fullmatch(r'[0-9a-f]{40}', commit) or not re.fullmatch(r'\d{8}[0-9a-f]{4}', stamp):
            raise ValueError('Invalid recorded build identity')
        if stamp[8:] != commit[:4]:
            raise ValueError('Recorded build stamp differs from commit')
    else:
        commit = run('git', '-C', str(root), 'rev-parse', 'HEAD')
        stamp = version_stamp(root)
    tools = build_tools()
    result = {}
    for channel in selected_channels:
        tag = f'testing-{policy["versionCode"]}-{channel}-{stamp}'
        manifest = dict(schema=1, channel=channel, code=policy['versionCode'],
                        name=policy['versionName'], desc='Testing build', commit=commit, artifacts=[])
        paths = []
        for package_name, prefix in identities(include_legacy):
            for mode in modes:
                for abi in ABIS:
                    name = f'{prefix}{mode}-{abi}-{stamp}.apk'
                    apk = root / channel / name
                    print(f'Validating {channel}: {name}', flush=True)
                    code, version, debuggable = inspect_identity(apk, tools, policy['certificateSha256'], package_name)
                    if code != policy['versionCode'] or version != f'{policy["versionName"]}({stamp})' or debuggable != (channel == 'debug'):
                        raise ValueError(f'{apk}: wrong version or build channel')
                    manifest['artifacts'].append(dict(mode=mode, abi=abi, packageName=package_name,
                        url=f'https://github.com/{policy["repository"]}/releases/download/{tag}/{name}',
                        sha256=checksum(apk),
                        certificateSha256=policy['certificateSha256']))
                    paths.append(apk)
        result[channel] = (tag, manifest, paths)
    return policy, result


def identities(include_legacy):
    return [(PACKAGE, '')] + ([(LEGACY_PACKAGE, 'legacy-private-')] if include_legacy else [])


def inspect_identity(apk, tools, certificate, package_name):
    return inspect(apk, tools, certificate) if package_name == PACKAGE else inspect(apk, tools, certificate, package_name)


def complete_artifacts(artifacts):
    packages = {a['packageName'] for a in artifacts}
    expected = {(mode, abi, package) for mode in MODES for abi in ABIS for package in packages}
    actual = [(a['mode'], a['abi'], a['packageName']) for a in artifacts]
    return PACKAGE in packages and packages <= {PACKAGE, LEGACY_PACKAGE} and len(actual) == len(set(actual)) and set(actual) == expected


def feed_documents(repository, channel, manifest, package_name=PACKAGE):
    # Older clients match only mode/ABI and trust only their original repository.
    # Keep their bootstrap feed unambiguous while new players select by identity.
    bootstrap = copy.deepcopy(manifest)
    bootstrap['artifacts'] = [a for a in bootstrap['artifacts'] if a['packageName'] == package_name]
    for artifact in bootstrap['artifacts']:
        artifact.pop('mirrors', None)
        artifact.pop('delta', None)
        if repository in PUBLIC_REPOSITORIES:
            for source in PUBLIC_REPOSITORIES:
                artifact['url'] = artifact['url'].replace(
                    f'https://github.com/{source}/', f'https://github.com/{repository}/', 1)
    return {f'channels/player-{channel}.json': manifest, f'channels/{channel}.json': bootstrap}


def next_version(policy):
    """Read every release page using API flags supported by older GitHub CLIs."""
    highest = policy['versionCode']
    page = 1
    while True:
        releases = api(f'repos/{policy["repository"]}/releases?per_page=100&page={page}')
        for release in releases:
            match = re.fullmatch(r'testing-(\d+)-(?:debug|release)-[0-9a-f]+', release['tag_name'])
            if match:
                highest = max(highest, int(match[1]))
        if len(releases) < 100:
            break
        page += 1
    if highest >= 2100000000:
        raise ValueError('Android versionCode limit reached')
    return highest + 1


def build_next_version(root, selected_channels, modes, allow_dirty=False, next_code=None, include_legacy=False):
    # Fail before remote version lookup or any expensive Gradle work. Keep the
    # Gradle guard too, since the checkout can change after this preflight.
    if 'release' in selected_channels and not allow_dirty:
        if run('git', '-C', str(root), 'status', '--porcelain'):
            raise ValueError(
                'Release builds require a clean working tree (the default includes release). '
                'Commit your changes first, rerun scripts/upload-apks.sh with --allow-dirty '
                'to build these local changes, or select --debug for debug only. '
                'No build or upload was started.')
    policy_path = root / 'updates.json'
    policy = json.loads(policy_path.read_text())
    # Include drafts and partial uploads, which may be ahead of the live feeds.
    next_code = next_version(policy) if next_code is None else next_code
    if not policy['versionCode'] < next_code <= 2100000000:
        raise ValueError('Build version must increase and remain within Android limits')
    tasks = [f':app:assemble{mode[0].upper() + mode[1:]}{abi[0].upper() + abi[1:]}{channel.title()}'
             for channel in selected_channels for mode in modes for abi in ABIS]
    print(f'Building version {next_code}: ' + ', '.join(tasks), flush=True)
    # Override only the build version, so release source-cleanliness checks remain valid.
    # Write updates.json only after successful assembly; a failed build leaves it unchanged.
    gradle_args = [str(root / 'gradlew'), *tasks,
                    f'-PwumingUploadVersionCode={next_code}', '--no-configuration-cache',
                    '--console=plain']
    if allow_dirty:
        gradle_args.append('-PallowDirtyRelease=true')
    stamp = None
    tools = None
    for package_name, prefix in identities(include_legacy):
        command = gradle_args + (['-PwumingLegacyPrivateIdentity=true'] if prefix else [])
        subprocess.run(command, cwd=root, check=True)
        if stamp is None:
            stamp = version_stamp(root)
            tools = build_tools()
        # Retain each identity before the next build reuses AGP's output paths.
        copies = []
        for channel in selected_channels:
            for mode in modes:
                for abi in ABIS:
                    name = f'{mode}-{abi}-{stamp}.apk'
                    matches = list((root / 'app/build/outputs/apk').glob(f'**/{channel}/{name}'))
                    if len(matches) != 1:
                        raise ValueError(f'Expected exactly one freshly built {name} for {channel}')
                    code, version, debug = inspect_identity(matches[0], tools, policy['certificateSha256'], package_name)
                    if (code, version, debug) != (next_code, f'{policy["versionName"]}({stamp})', channel == 'debug'):
                        raise ValueError(f'{name}: build did not produce the requested version')
                    copies.append((matches[0], root / channel / (prefix + name)))
        for source, destination in copies:
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(source, destination)
    policy['versionCode'] = next_code
    fd, temporary = tempfile.mkstemp(prefix='.updates-', dir=root)
    try:
        with os.fdopen(fd, 'w') as out:
            json.dump(policy, out, indent=2)
            out.write('\n')
        os.chmod(temporary, policy_path.stat().st_mode & 0o777)
        os.replace(temporary, policy_path)
    finally:
        Path(temporary).unlink(missing_ok=True)
    print(f'Updated updates.json versionCode to {next_code}.', flush=True)


def download_checked(url, path, digest, limit):
    run('curl', '-fsSL', '--proto', '=https', '--proto-redir', '=https',
        '--max-time', '120', '--retry', '1', '--max-filesize', str(limit),
        '--output', str(path), url)
    if path.stat().st_size > limit or checksum(path) != digest:
        raise ValueError('Download checksum or size mismatch')


def generate_delta(base, target):
    generate = runpy.run_path(str(ROOT / 'scripts/build/apk-delta.py'))['generate']
    return generate(base, target)


def stage_deltas(old, manifest, paths, prefixes, upload):
    """Only add metadata after at least one verified patch is publicly available."""
    if not old or old.get('channel') != manifest.get('channel') or old['code'] >= manifest['code']:
        return
    keys = ('packageName', 'mode', 'abi', 'certificateSha256')
    for target, apk in zip(manifest['artifacts'], paths, strict=True):
        try:
            previous, = [a for a in old.get('artifacts', []) if all(a[k] == target[k] for k in keys)]
            with tempfile.TemporaryDirectory() as directory:
                base = Path(directory) / 'base.apk'
                for url in [previous['url'], *previous.get('mirrors', [])]:
                    if not any(re.fullmatch(re.escape(prefix) + r'[\w.-]+/[\w.-]+\.apk', url)
                               for prefix in prefixes) or '..' in url:
                        continue
                    try:
                        download_checked(url, base, previous['sha256'], 128 * 1024 * 1024)
                        break
                    except (OSError, ValueError, subprocess.CalledProcessError):
                        continue
                else:
                    raise ValueError('No verified previous APK')
                data, metadata = generate_delta(base, apk)
                if metadata['baseSha256'] != previous['sha256'] or checksum(apk) != target['sha256']:
                    raise ValueError('APK changed during generation')
                patch = Path(directory) / f'{apk.stem}-from-{old["code"]}.wmd'
                patch.write_bytes(data)
                urls = []
                for prefix in prefixes:
                    try:
                        url = upload(prefix, patch, metadata)
                        urls.append(url)
                    except Exception as error:
                        print(f'{patch.name} unavailable on {prefix} ({type(error).__name__})', file=sys.stderr)
                if not urls:
                    raise ValueError('No verified patch copy')
                target.update(size=apk.stat().st_size, delta=dict(metadata, url=urls[0], mirrors=urls[1:]))
                print(f'{apk.name}: {len(data)} patch bytes from build {old["code"]}', flush=True)
        except Exception as error:
            # No optional patch failure may prevent publishing a verified full APK.
            print(f'{apk.name}: full APK only ({type(error).__name__})', file=sys.stderr)


def github_prefix(repository):
    return f'https://github.com/{repository}/releases/download/'


def github_patch_upload(releases, tag):
    def upload(prefix, patch, metadata):
        repository, assets = releases[prefix]
        upload_github_assets(repository, tag, 'incremental', [patch], [metadata], assets)
        url = prefix + tag + '/' + patch.name
        download_checked(url, patch.with_suffix('.download'), metadata['sha256'], metadata['size'])
        return url
    return upload


def restore_delta_fields(old, manifest):
    # A retry cannot derive a previous base from an already advanced feed.
    if old['code'] == manifest['code']:
        for row in manifest['artifacts']:
            for previous in old['artifacts']:
                if all(previous.get(k) == row.get(k) for k in ('packageName', 'mode', 'abi', 'sha256')):
                    for field in ('delta', 'size'):
                        if field in previous:
                            row.setdefault(field, previous[field])


def validate_advance(old, new):
    if old['code'] > new['code'] or (old['code'] == new['code'] and old != new):
        raise ValueError('Increment versionCode in updates.json before publishing different APKs')


def find_release(endpoint, tag):
    # GitHub's tag lookup excludes drafts. The authenticated release list includes them.
    page = 1
    while True:
        releases = api(endpoint + f'/releases?per_page=100&page={page}')
        for release in releases:
            if release['tag_name'] == tag:
                return release
        if len(releases) < 100:
            return None
        page += 1


def upload_github_assets(repository, tag, channel, paths, artifacts, remote_assets):
    assets = {asset['name']: asset for asset in remote_assets}
    pending = []
    # Preflight all existing assets before starting workers. Never overwrite a
    # published filename; a failed batch can resume only the missing APKs.
    for index, (apk, artifact) in enumerate(zip(paths, artifacts), 1):
        existing = assets.get(apk.name)
        if existing is None:
            pending.append((index, apk))
        elif (existing.get('digest') != 'sha256:' + artifact['sha256'] or
              existing['size'] != apk.stat().st_size):
            raise ValueError('Existing release asset differs; increment the version')
        else:
            print(f'Already uploaded [{index}/{len(paths)}]: {apk.name}', flush=True)

    def upload(item):
        index, apk = item
        print(f'Uploading {channel} [{index}/{len(paths)}]: {apk.name}', flush=True)
        options = {'timeout': 120} if apk.suffix == '.wmd' else {}
        run('gh', 'release', 'upload', tag, str(apk), '--repo', repository, **options)
        print(f'Uploaded: {apk.name}', flush=True)

    # Three independent gh processes overlap network transfers without flooding
    # the connection. Join every worker before verification or feed publication.
    with ThreadPoolExecutor(max_workers=3) as pool:
        futures = [pool.submit(upload, item) for item in pending]
        try:
            for future in as_completed(futures):
                future.result()
        except BaseException:
            for future in futures:
                future.cancel()
            raise


def github_release(repository, tag, manifest, paths, target=None, notes=''):
    endpoint = f'repos/{repository}'
    channel = manifest.get('channel', 'testing')
    release = find_release(endpoint, tag)
    if release is None:
        run('gh', 'release', 'create', tag, '--repo', repository, '--draft', '--prerelease',
            '--title', tag, '--notes', notes, '--latest=false', *(['--target', target] if target else []))
        # The authenticated release list can lag a successful creation.
        # Retry only the read so we never create a second draft.
        for delay in (0, 1, 2, 4, 8):
            if delay:
                time.sleep(delay)
            release = find_release(endpoint, tag)
            if release is not None:
                break
        else:
            raise ValueError('Created draft is not visible yet; retry publication')
    if not release['prerelease']:
        raise ValueError('Expected a testing prerelease')
    if target and release['target_commitish'] != target:
        raise ValueError('Existing tag targets a different revision')
    upload_github_assets(repository, tag, channel, paths, manifest['artifacts'], release['assets'])
    # GitHub reports the digest computed by its upload service. Check it before exposing the channel.
    print(f'Verifying uploaded {channel} APK checksums and sizes...', flush=True)
    release = api(endpoint + '/releases/' + str(release['id']))
    assets = {asset['name']: asset for asset in release['assets']}
    for apk, artifact in zip(paths, manifest['artifacts'], strict=True):
        if assets[apk.name].get('digest') != 'sha256:' + artifact['sha256'] or assets[apk.name]['size'] != apk.stat().st_size:
            raise ValueError('Uploaded APK checksum or size mismatch')
    if release['draft']:
        run('gh', 'release', 'edit', tag, '--repo', repository, '--draft=false', '--prerelease', '--latest=false')
    print(f'Verified {channel}: {len(paths)} signed APKs uploaded.', flush=True)
    return release


def publish(policy, channels, advance_feed=True):
    repository = policy['repository']
    if not repository or repository.count('/') != 1:
        raise ValueError('Configure your own update repository in updates.json before publishing')
    endpoint = f'repos/{repository}'
    print(f'Checking GitHub repository: {repository}', flush=True)
    remote = api(endpoint)
    if remote['private']:
        raise ValueError('The updater repository must be public')
    # Bootstrap only an empty repository; no public download instructions are created.
    if remote['size'] == 0:
        try:
            api(endpoint + '/git/ref/heads/main')
        except subprocess.CalledProcessError:
            run('gh', 'api', endpoint + '/contents/channels/.gitkeep', '--method', 'PUT', '--input', '-',
                input=json.dumps({'message': 'Initialize update channels', 'branch': 'main', 'content': ''}))
    head = api(endpoint + '/git/ref/heads/main')['object']['sha']
    tree = api(endpoint + '/git/commits/' + head)['tree']['sha']
    complete_channels = {}
    channels = copy.deepcopy(channels)
    for channel, (tag, manifest, paths) in channels.items():
        print(f'Preparing {channel} publication: {tag}', flush=True)
        old = None
        complete = complete_artifacts(manifest['artifacts'])
        try:
            try:
                existing = api(endpoint + '/contents/channels/player-' + channel + '.json?ref=main')
            except subprocess.CalledProcessError as error:
                if '404' not in error.stderr:
                    raise
                existing = api(endpoint + '/contents/channels/' + channel + '.json?ref=main')
        except subprocess.CalledProcessError as error:
            if '404' not in error.stderr:
                raise
        else:
            old = json.loads(base64.b64decode(existing['content']))
            restore_delta_fields(old, manifest)
            if complete:
                validate_advance(old, manifest)
            elif old['code'] > manifest['code']:
                raise ValueError('Cannot upload a version older than the live channel')
            elif old['code'] == manifest['code']:
                old_assets = {(a['mode'], a['abi'], a['packageName']): a for a in old['artifacts']}
                if any(old_assets.get((a['mode'], a['abi'], a['packageName'])) != a for a in manifest['artifacts']):
                    raise ValueError('Increment versionCode before publishing different APKs')
        release = github_release(repository, tag, manifest, paths)
        if complete:
            prefix = github_prefix(repository)
            stage_deltas(old, manifest, paths, [prefix],
                         github_patch_upload({prefix: (repository, release['assets'])}, tag))
            complete_channels[channel] = (tag, manifest, paths)
        else:
            print(f'{channel} feed unchanged: publish all three modes together to advance this channel.')
    if not complete_channels:
        return
    def commit_feeds():
        print('Updating feeds: ' + ', '.join(complete_channels), flush=True)
        entries = [dict(path=path, mode='100644', type='blob', content=json.dumps(document, indent=2) + '\n')
                   for channel, (_, manifest, _) in complete_channels.items()
                   for path, document in feed_documents(repository, channel, manifest).items()]
        new_tree = api(endpoint + '/git/trees', {'base_tree': tree, 'tree': entries})['sha']
        commit = api(endpoint + '/git/commits', {'message': f'Publish testing build {policy["versionCode"]}',
                                              'tree': new_tree, 'parents': [head]})['sha']
        # A concurrent publisher causes a non-fast-forward failure instead of overwriting its channels.
        run('gh', 'api', endpoint + '/git/refs/heads/main', '--method', 'PATCH', '--input', '-',
            input=json.dumps({'sha': commit, 'force': False}))
        print('Updated feeds: ' + ', '.join(complete_channels), flush=True)
    if advance_feed:
        commit_feeds()
    return commit_feeds



def publish_public_pair(policy, channels):
    if policy['repository'] not in PUBLIC_REPOSITORIES:
        raise ValueError('Public mirrors are limited to the two configured player repositories')
    mirror = next(repo for repo in PUBLIC_REPOSITORIES if repo != policy['repository'])
    channels = copy.deepcopy(channels)
    for _, manifest, _ in channels.values():
        for artifact in manifest['artifacts']:
            artifact['mirrors'] = [artifact['url'].replace(
                f"https://github.com/{policy['repository']}/", f'https://github.com/{mirror}/', 1)]
    # Verify both immutable copies before either channel can advertise them.
    primary_commit = publish(policy, channels, advance_feed=False)
    mirror_commit = publish({**policy, 'repository': mirror}, channels, advance_feed=False)
    if primary_commit is not None:
        primary_commit()
    if mirror_commit is not None:
        mirror_commit()


TV_BRANCH = 'release/catalog-testing'
TV_FEED = 'repos/3togo/TV-updates/contents/channels/player-verification.json'
TV_ID = dict(packageName=LEGACY_PACKAGE + '.verification', mode='leanback', abi='armeabi_v7a',
             certificateSha256='43835468ebb93b20aa34c1fc12775583f1b6b6280ff87826b0ef6b1425a1795b')


def tv_feed():
    item = api(f'{TV_FEED}?ref={TV_BRANCH}')
    return item['sha'], json.loads(base64.b64decode(item['content']))


def validate_tv_feed(feed):
    if (feed['channel'] != 'verification' or feed['schema'] != 1 or len(feed['artifacts']) != 1 or
            any(feed['artifacts'][0].get(k) != v for k, v in TV_ID.items())):
        raise ValueError('Expected the dedicated ARM32 TV testing feed')


def tv_preview(root, publish_live):
    sha, old = tv_feed()
    validate_tv_feed(old)
    policy = json.loads((root / 'updates.json').read_text())
    if policy['repository'] != PUBLIC_REPOSITORIES[0] or (root / 'edition.json').exists():
        raise ValueError('Use the public player checkout without private extensions')
    commit = run('git', '-C', str(root), 'rev-parse', 'HEAD')
    def verify_source():
        if run('git', '-C', str(root), 'rev-parse', 'HEAD') != commit or run('git', '-C', str(root), 'status', '--porcelain'):
            raise ValueError('Use an unchanged clean checkout for publication')

    if publish_live:
        verify_source()
        if api(f'repos/{PUBLIC_REPOSITORIES[0]}/commits/main')['sha'] != commit:
            raise ValueError('Publish from the current public main revision')
    code = max(old['code'], policy['versionCode']) + 1
    version = policy['versionName'].split('-')[0]
    tag = f'v{version}-player-preview.{code}'
    print(f'Building ARM32 TV preview {code} from {commit}', flush=True)
    subprocess.run(['./gradlew-safe', '--no-configuration-cache', '-PwumingLegacyPrivateIdentity=true',
                    f'-PwumingUploadVersionCode={code}', '-PwumingEphemeralSigning=true',
                    '-PwumingVerificationUpdates=true', ':app:assembleLeanbackArmeabi_v7aVerification'],
                   cwd=root, check=True)
    folder = root / 'app/build/outputs/apk/leanbackArmeabi_v7a/verification'
    source, = folder.glob('*.apk')
    stamp = version_stamp(root)
    if source.name != f'leanback-armeabi_v7a-{stamp}.apk':
        raise ValueError('Unexpected TV build output')
    tools = build_tools()
    identity = inspect(source, tools, TV_ID['certificateSha256'], TV_ID['packageName'])
    if identity != (code, f'{policy["versionName"]}({stamp})', True):
        raise ValueError('Wrong TV version or build type')
    output = root / 'build/player-previews' / tag
    output.mkdir(parents=True, exist_ok=True)
    apk = output / f'legacy-private-{source.stem}-{code}.apk'
    shutil.copyfile(source, apk)
    prefixes = [github_prefix(repo) for repo in PUBLIC_REPOSITORIES]
    urls = [prefix + tag + '/' + apk.name for prefix in prefixes]
    artifact = dict(TV_ID, url=urls[0], mirrors=urls[1:], size=apk.stat().st_size, sha256=checksum(apk))
    manifest = dict(schema=1, channel='verification', code=code, commit=commit,
                    name=f'{version} Private Player Preview {code}', desc='播放器更新', artifacts=[artifact])
    releases = {}
    if publish_live:
        verify_source()
        for repo, prefix, url in zip(PUBLIC_REPOSITORIES, prefixes, urls):
            release = github_release(repo, tag, manifest, [apk], commit if repo == PUBLIC_REPOSITORIES[0] else None,
                                     'ARM32 TV testing release. For manual installation use the signed APK.')
            download_checked(url, output / 'download.tmp', artifact['sha256'], artifact['size'])
            (output / 'download.tmp').unlink()
            releases[prefix] = (repo, release['assets'])

    def preview_patch(prefix, patch, metadata):
        shutil.copyfile(patch, output / patch.name)
        return prefix + tag + '/' + patch.name

    stage_deltas(old, manifest, [apk], prefixes,
                 github_patch_upload(releases, tag) if publish_live else preview_patch)
    if 'delta' in artifact:
        size = artifact['delta']['size'] / 1_000_000
        manifest['desc'] = f'從 {old["code"]} 版更新約需下載 {size:.2f} MB。若增量更新失敗，將自動下載完整安裝檔。'
    data = (json.dumps(manifest, indent=2, ensure_ascii=False) + '\n').encode()
    if not publish_live:
        (output / 'dry-run.json').write_bytes(data)
        print(f'Dry run only. No release or feed changed. See {output}')
        return
    body = dict(branch=TV_BRANCH, sha=sha, message=f'Offer ARM32 TV preview {code}',
                content=base64.b64encode(data).decode())
    run('gh', 'api', TV_FEED, '--method', 'PUT', '--input', '-', input=json.dumps(body))
    if tv_feed()[1] != manifest:
        raise ValueError('Live feed differs after publication. Check before retrying.')
    (output / 'published.json').write_bytes(data)
    print(f'Published and verified {tag}')
    if os.environ.get('WUMING_GITEE_REPOSITORY'):
        subprocess.run([sys.executable, str(ROOT / 'scripts/publish-gitee-updates.py'), '--tv-preview'], check=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--tv-preview', action='store_true', help='Build the next ARM32 TV preview. Add --publish to upload and advance the testing feed.')
    parser.add_argument('--publish', action='store_true', help='Upload verified APKs and advance both public update channels')
    parser.add_argument('--build-root', type=Path, default=ROOT, help='Checkout containing the built APKs (local changes are allowed)')
    parser.add_argument('--build-next-version', action='store_true', help='Increment version and build selected APKs before publishing')
    parser.add_argument('--allow-dirty', action='store_true', help='Allow release builds with uncommitted changes')
    parser.add_argument('--include-legacy-private', action='store_true', help='Build and publish SDK-free APKs for both installed player identities')
    parser.add_argument('--public-mirror', action='store_true', help='Verify releases in both public GitHub repositories before advancing feeds')
    channel = parser.add_mutually_exclusive_group()
    channel.add_argument('--debug', action='store_true')
    channel.add_argument('--release', action='store_true')
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--leanback', action='store_true')
    mode.add_argument('--leanback-lite', action='store_true')
    mode.add_argument('--mobile', action='store_true')
    args = parser.parse_args()
    selected_channels = ('debug',) if args.debug else ('release',) if args.release else ('debug', 'release')
    modes = ('leanback',) if args.leanback else ('leanback_lite',) if args.leanback_lite else ('mobile',) if args.mobile else MODES
    try:
        root = args.build_root.resolve()
        # Serialize build/version/upload operations in this checkout.
        lock_dir = root / 'build'
        lock_dir.mkdir(exist_ok=True)
        upload_lock = (lock_dir / '.apk-upload.lock').open('a')
        try:
            fcntl.flock(upload_lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise ValueError('Another APK upload is running in this checkout')
        if args.tv_preview:
            if any((args.debug, args.release, args.mobile, args.leanback, args.leanback_lite,
                    args.allow_dirty, args.build_next_version, args.include_legacy_private, args.public_mirror)):
                raise ValueError('--tv-preview manages its own version, build and mirrors')
            tv_preview(root, args.publish)
            sys.exit(0)
        if args.build_next_version:
            if not args.publish:
                raise ValueError('--build-next-version requires --publish')
            build_next_version(root, selected_channels, modes, allow_dirty=args.allow_dirty, include_legacy=args.include_legacy_private)
        policy, channels = prepare(args.build_root.resolve(), selected_channels, modes, include_legacy=args.include_legacy_private)
        if args.publish:
            if args.public_mirror:
                publish_public_pair(policy, channels)
            else:
                publish(policy, channels)
        else:
            print(f'Validated {sum(len(paths) for _, _, paths in channels.values())} APKs: package, channel, version, and pinned signing certificate.')
    except (ValueError, OSError) as error:
        parser.exit(1, f'Upload failed: {error}\n')
    except subprocess.CalledProcessError as error:
        detail = (error.stderr or '').strip()
        parser.exit(1, f'Upload failed: {error.cmd[0]} exited with status {error.returncode}.\n'
                       + (detail + '\n' if detail else 'See the command output above for details.\n'))
