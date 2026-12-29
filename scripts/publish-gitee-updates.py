#!/usr/bin/env python3
"""Publish debug APKs or mirror a verified TV preview to Gitee."""
import argparse
import copy
import base64
import fcntl
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

import requests

ROOT = Path(__file__).resolve().parent.parent
spec = importlib.util.spec_from_file_location('publish_updates', ROOT / 'scripts/publish-updates.py')
common = importlib.util.module_from_spec(spec)
spec.loader.exec_module(common)
REPOSITORY = os.environ.get('WUMING_GITEE_REPOSITORY', '')
BRANCH = 'release'
DEFAULT_TOKEN_FILE = Path('~/.config/gitee/TV-updates/token.txt')


def load_token(token_file=None):
    token = os.environ.get('GITEE_TOKEN')
    if token:
        return token
    override = os.environ.get('GITEE_TOKEN_FILE')
    path = token_file or (Path(override) if override else DEFAULT_TOKEN_FILE)
    try:
        token = Path(path).expanduser().read_text().strip()
    except FileNotFoundError:
        token = ''
    if not token:
        raise ValueError('Set GITEE_TOKEN or GITEE_TOKEN_FILE, or configure ~/.config/gitee/TV-updates/token.txt')
    return token


class AttachmentAdapter(requests.adapters.HTTPAdapter):
    def send(self, request, **kwargs):
        # Bound each socket write while retaining multipart length and boundary.
        if request.method == 'POST' and request.url.endswith('/attach_files') and isinstance(request.body, bytes):
            request.body = io.BytesIO(request.body)
            # requests applies its connection timeout to socket writes too.
            kwargs['timeout'] = (600, 300)
        return super().send(request, **kwargs)


class Gitee:
    def __init__(self, token):
        self.session = requests.Session()
        self.session.mount(f'https://gitee.com/api/v5/repos/{REPOSITORY}/releases/', AttachmentAdapter())
        self.session.headers['Authorization'] = 'Bearer ' + token

    def api(self, path='', method='GET', **kwargs):
        response = self.session.request(method, f'https://gitee.com/api/v5/repos/{REPOSITORY}{path}',
                                        timeout=(30, 300), **kwargs)
        if not response.ok:
            # Report only a scalar error message, never headers or an entire response.
            # Redact the credential even if an upstream error echoes it.
            detail = ""
            try:
                payload = response.json()
                message = payload.get('message', payload.get('error', '')) if isinstance(payload, dict) else ''
                if isinstance(message, str):
                    token = self.session.headers['Authorization'].removeprefix('Bearer ')
                    detail = ': ' + message.replace(token, '[redacted]')[:300]
            except ValueError:
                pass
            raise ValueError(f'Gitee {method} {path.split("?")[0]}: HTTP {response.status_code}{detail}')
        return response.json() if response.content else None

    def releases(self):
        return self.pages('/releases')

    def pages(self, path):
        result = []
        page = 1
        while True:
            batch = self.api(f'{path}?per_page=100&page={page}')
            result.extend(batch)
            if len(batch) < 100:
                return result
            page += 1

    def feed(self):
        file = self.api(f'/contents/channels/debug.json?ref={BRANCH}')
        return file, json.loads(base64.b64decode(file['content']))


TV_TAG = re.compile(r'v\d+(?:\.\d+)+-player-preview\.(\d+)')


def retention_candidates(releases, live_code, protected_urls, incoming=None):
    """Keep two builds at rest, or the latest completed build before a new upload."""
    if incoming is not None and incoming < live_code:
        raise ValueError('Cannot mirror an older build')
    eligible = []
    complete = set()
    for release in releases:
        tag = release['tag_name']
        match = re.fullmatch(r'testing-(\d+)-debug-[0-9a-f]+', tag)
        if not match and release.get('prerelease'):
            match = TV_TAG.fullmatch(tag)
        if not match or release.get('draft'):
            continue
        code = int(match[1])
        if code > live_code:
            if incoming is not None and code != incoming and any(
                    a['name'].endswith(('.apk', '.wmd')) for a in release['assets']):
                raise ValueError('Unexpected newer build on Gitee. Review before cleanup.')
            continue
        for asset in release['assets']:
            if asset['name'].endswith('.apk'):
                complete.add(code)
            if asset['name'].endswith(('.apk', '.wmd')):
                eligible.append((code, release, asset))
    count = 1 if incoming is not None and incoming > live_code else 2
    keep = set(sorted(complete, reverse=True)[:count])
    keep.add(live_code)
    return [(release, asset) for code, release, asset in eligible
            if code not in keep and asset.get('browser_download_url') not in protected_urls]


def feed_urls(feed):
    urls = set()
    for row in feed['artifacts']:
        for item in (row, row.get('delta')):
            if item:
                urls.update([item['url'], *item.get('mirrors', [])])
    return urls


def prune_builds(client, releases, feed, incoming=None, *, dry_run=False, protected=()):
    urls = feed_urls(feed).union(protected)
    candidates = retention_candidates(releases, feed['code'], urls, incoming)
    # Gitee omits attachment IDs from release listings. Resolve every ID first.
    attachments = {}
    plan = []
    for release, asset in candidates:
        rid = int(release['id'])
        if rid not in attachments:
            attachments[rid] = client.pages(f'/releases/{rid}/attach_files')
        matches = [a for a in attachments[rid] if a['name'] == asset['name']]
        if len(matches) != 1:
            raise ValueError('Cannot identify obsolete Gitee attachment unambiguously')
        path = f'/releases/{rid}/attach_files/{int(matches[0]["id"])}'
        plan.append((path, release['tag_name'], asset['name']))
    for path, tag, name in plan:
        if not dry_run:
            client.api(path, 'DELETE')
        print('Would remove' if dry_run else 'Removed', tag, name, flush=True)


def choose_version(local, releases, feed, requested=None):
    highest = max(local, feed['code'])
    for release in releases:
        match = re.fullmatch(r'testing-(\d+)-(?:debug|release)-[0-9a-f]+', release['tag_name'])
        if match:
            highest = max(highest, int(match[1]))
    code = highest + 1 if requested is None else requested
    if not highest < code <= 2100000000:
        raise ValueError(f'New version must exceed local and published versions ({highest})')
    return code


def verify_download(url, apk, expected):
    # Public unauthenticated download verifies the same route used by the app.
    digest = hashlib.sha256()
    size = 0
    with requests.get(url, stream=True, timeout=(30, 300)) as response:
        if response.status_code != 200:
            raise ValueError(f'Public APK download failed: HTTP {response.status_code}')
        for chunk in response.iter_content(1024 * 1024):
            digest.update(chunk)
            size += len(chunk)
    if digest.hexdigest() != expected or size != apk.stat().st_size:
        raise ValueError(f'{apk.name}: remote APK checksum or size mismatch; feed unchanged')


def ensure_attachment(client, release, names, path, metadata):
    if path.name not in names:
        mime = 'application/octet-stream' if path.suffix == '.wmd' else 'application/vnd.android.package-archive'
        with path.open('rb') as stream:
            client.api(f'/releases/{int(release["id"])}/attach_files', 'POST',
                       files={'file': (path.name, stream, mime)})
    verify_download(metadata['url'], path, metadata['sha256'])


def publish(client, policy, channels, advance_feed=True):
    channels = copy.deepcopy(channels)
    tag, manifest, paths = channels['debug']
    for artifact in manifest['artifacts']:
        artifact['url'] = artifact['url'].replace(
            f'https://github.com/{policy["repository"]}/', f'https://gitee.com/{REPOSITORY}/', 1)
    if {(a['mode'], a['abi']) for a in manifest['artifacts']} != {(m, a) for m in common.MODES for a in common.ABIS}:
        raise ValueError('Gitee debug feed requires all six variants')
    original, old = client.feed()
    common.restore_delta_fields(old, manifest)
    common.validate_advance(old, manifest)
    releases = client.releases()
    release = next((r for r in releases if r['tag_name'] == tag), None)
    if release and not release['prerelease']:
        raise ValueError('Expected a testing prerelease')
    prune_builds(client, releases, old, manifest['code'])
    if release is None:
        release = client.api('/releases', 'POST', json=dict(
            tag_name=tag, name=tag, body='Testing build', prerelease=True, target_commitish=BRANCH))
    names = {a['name'] for a in release['assets']}
    for index, (apk, artifact) in enumerate(zip(paths, manifest['artifacts']), 1):
        ensure_attachment(client, release, names, apk, artifact)
        print(f'Verified [{index}/6]: {apk.name}', flush=True)

    def upload_patch(prefix, patch, metadata):
        url = prefix + tag + '/' + patch.name
        ensure_attachment(client, release, names, patch, dict(metadata, url=url))
        return url

    common.stage_deltas(old, manifest, paths, [f'https://gitee.com/{REPOSITORY}/releases/download/'], upload_patch)

    def commit_feed():
        # Compare-and-swap protects concurrent feed publication; no upload can expose a partial feed.
        current, _ = client.feed()
        if current['sha'] != original['sha']:
            raise ValueError('Gitee feed changed during upload; retry to revalidate')
        if old != manifest:
            content = base64.b64encode((json.dumps(manifest, indent=2) + '\n').encode()).decode()
            client.api('/contents/channels/debug.json', 'PUT', json=dict(
                branch=BRANCH, sha=original['sha'], content=content,
                message=f'Publish testing build {policy["versionCode"]}'))
        print(f'Published Gitee debug version {policy["versionCode"]}: https://gitee.com/{REPOSITORY}/releases/tag/{tag}', flush=True)
    if advance_feed:
        commit_feed()
    return commit_feed


TV_BRANCH = 'catalog-testing'
TV_PATH = '/contents/channels/verification.json'


def tv_state(client):
    row = client.api(f'{TV_PATH}?ref={TV_BRANCH}')
    return row['sha'], json.loads(base64.b64decode(row['content']))


def mirror_tv(client, directory, dry_run=False):
    """Mirror the published TV feed without creating another GitHub version."""
    _, source = common.tv_feed()
    original, old = tv_state(client)
    manifest = copy.deepcopy(source)
    common.validate_tv_feed(old)
    common.validate_tv_feed(manifest)
    artifact, = manifest['artifacts']
    code = manifest['code']
    tag = artifact['url'].split('/')[-2]
    match = TV_TAG.fullmatch(tag)
    if not match or int(match[1]) != code or not 0 < old['code'] <= code:
        raise ValueError('Unexpected TV preview tag')
    prefix = f'https://gitee.com/{REPOSITORY}/releases/download/{tag}/'
    files = []
    for meta in [artifact] + ([artifact['delta']] if 'delta' in artifact else []):
        name = meta['url'].split('/')[-1]
        suffix = '.apk' if meta is artifact else '.wmd'
        urls = [meta['url'], *meta.get('mirrors', [])]
        allowed = {common.github_prefix(repo) + tag + '/' + name for repo in common.PUBLIC_REPOSITORIES}
        if ('..' in name or not re.fullmatch(r'[\w.-]+', name) or not name.endswith(suffix)
                or not set(urls) <= allowed or len(set(urls)) != len(urls)):
            raise ValueError('Unexpected TV artifact URL')
        path = directory / name
        for url in urls:
            try:
                common.download_checked(url, path, meta['sha256'], meta['size'])
                break
            except (OSError, ValueError, subprocess.CalledProcessError):
                if url == urls[-1]:
                    raise
        if path.stat().st_size != meta['size']:
            raise ValueError('TV attachment mismatch')
        # UpdateManifest permits three APK URLs and two patch URLs in total.
        meta.update(url=prefix + name, mirrors=urls[:2 if meta is artifact else 1])
        files.append((path, meta))
    common.validate_advance(old, manifest)
    releases = client.releases()
    release = next((r for r in releases if r['tag_name'] == tag), None)
    if release and not release['prerelease']:
        raise ValueError('Expected TV prerelease')
    if tv_state(client) != (original, old):
        raise ValueError('TV feed changed before cleanup')
    live_url = old['artifacts'][0]['url']
    if not any((m := TV_TAG.fullmatch(r['tag_name'])) and int(m[1]) == old['code']
               and any(a.get('browser_download_url') == live_url for a in r['assets']) for r in releases):
        raise ValueError('Live TV APK is missing')
    prune_builds(client, releases, old, code, dry_run=dry_run)
    if dry_run:
        print(f'Validated TV build {code}. No Gitee changes made.')
        return
    if release is None:
        release = client.api('/releases', 'POST', json=dict(tag_name=tag, name=tag, prerelease=True,
                             target_commitish=TV_BRANCH, body='ARM32 TV testing release'))
    names = {a['name'] for a in release['assets']}
    for path, meta in files:
        ensure_attachment(client, release, names, path, meta)
    if old != manifest:
        if tv_state(client) != (original, old) or common.tv_feed()[1] != source:
            raise ValueError('TV feed changed during upload')
        content = base64.b64encode((json.dumps(manifest, ensure_ascii=False, indent=2) + '\n').encode()).decode()
        client.api(TV_PATH, 'PUT', json=dict(branch=TV_BRANCH, sha=original, content=content,
                                            message=f'Publish TV verification build {code}'))
    if tv_state(client)[1] != manifest:
        raise ValueError('Gitee TV verification feed mismatch')
    print(f'Verified Gitee TV build {code}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--tv-preview', action='store_true', help='Mirror the latest GitHub TV preview with two-build retention')
    parser.add_argument('--version', type=int, help='Require this exact next version')
    parser.add_argument('--resume', action='store_true', help='Reuse validated APKs without rebuilding')
    parser.add_argument('--dry-run', action='store_true', help='Validate local debug APKs offline or preview TV cleanup with read-only network access')
    parser.add_argument('--token-file', type=Path, help='Override the home-relative Gitee token file')
    args = parser.parse_args()
    lock_dir = ROOT / 'build'
    lock_dir.mkdir(exist_ok=True)
    if args.tv_preview and (args.resume or args.version is not None):
        parser.error('TV mirroring always uses the published GitHub version')
    lock_name = '.tv-mirror.lock' if args.tv_preview else '.apk-upload.lock'
    with (lock_dir / lock_name).open('a') as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise ValueError('Another APK upload is running in this checkout')
        marker = lock_dir / '.gitee-debug-built.json'
        if args.dry_run and not args.tv_preview:
            common.prepare(ROOT, ('debug',))
            print('Validated all six local debug APKs.')
            return
        if not REPOSITORY or REPOSITORY.count('/') != 1:
            raise ValueError('Set WUMING_GITEE_REPOSITORY to your own owner/repository before publishing')
        token = load_token(args.token_file)
        client = Gitee(token)
        if client.api()['private']:
            raise ValueError('Update repository must be public')
        if args.tv_preview:
            with tempfile.TemporaryDirectory() as directory:
                mirror_tv(client, Path(directory), args.dry_run)
            return
        policy = json.loads((ROOT / 'updates.json').read_text())
        if marker.exists():
            state = json.loads(marker.read_text())
            if state['code'] != policy['versionCode'] or (args.version and args.version != state['code']):
                raise ValueError('Pending Gitee upload differs from requested/local version')
            print(f'Resuming completed build {state["code"]}.', flush=True)
        elif not args.resume:
            _, feed = client.feed()
            code = choose_version(policy['versionCode'], client.releases(), feed, args.version)
            common.build_next_version(ROOT, ('debug',), common.MODES, next_code=code)
            # Mark only a successfully built, validated set; a build failure must rebuild.
            marker.write_text(json.dumps({'code': code}) + '\n')
        elif args.version and args.version != policy['versionCode']:
            raise ValueError('--resume version must match updates.json')
        policy, channels = common.prepare(ROOT, ('debug',))
        publish(client, policy, channels)
        marker.unlink(missing_ok=True)


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, requests.RequestException, subprocess.CalledProcessError) as error:
        # requests errors can include signed URLs; only report their type.
        detail = type(error).__name__ if isinstance(error, requests.RequestException) else str(error)
        print(f'Gitee upload failed: {detail}', file=sys.stderr)
        sys.exit(1)
