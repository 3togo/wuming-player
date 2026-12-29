#!/usr/bin/env python3
"""Build once, verify both GitHub/Gitee distributions, then advance their debug feeds."""
import argparse
import base64
import copy
import fcntl
import importlib.util
import json
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parent.parent
spec = importlib.util.spec_from_file_location('gitee_updates', ROOT / 'scripts/publish-gitee-updates.py')
gitee = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gitee)
common = gitee.common


def mirrored_channels(policy, channels):
    channels = copy.deepcopy(channels)
    for _, manifest, paths in channels.values():
        for artifact in manifest['artifacts']:
            github_url = artifact['url']
            gitee_url = github_url.replace(f'https://github.com/{policy["repository"]}/',
                                           f'https://gitee.com/{gitee.REPOSITORY}/', 1)
            artifact['mirrors'] = [github_url, gitee_url]
    return channels


def publish_both(client, policy, channels):
    channels = mirrored_channels(policy, channels)
    # Upload and verify BOTH copies before either feed can advertise the release.
    # Each final commit is optimistic. If one commit fails, --resume repairs it;
    # clients accept a lagging feed and both advertised APK copies already exist.
    github_commit = common.publish(policy, channels, advance_feed=False)
    gitee_commit = gitee.publish(client, policy, channels, advance_feed=False)
    github_commit()
    gitee_commit()


def prune_old_apks(client, policy):
    endpoint = f'repos/{policy["repository"]}'
    github_file = common.api(endpoint + '/contents/channels/debug.json?ref=main')
    github_feed = json.loads(base64.b64decode(github_file['content']))
    _, gitee_feed = client.feed()
    feeds = [github_feed, gitee_feed]
    if github_feed['code'] != gitee_feed['code']:
        raise ValueError('Retention requires both debug feeds at the same version; resume publication first')
    for feed in feeds:
        if len(feed['artifacts']) != 6:
            raise ValueError('Retention requires a complete six-APK debug feed')
    gitee.prune_builds(client, client.releases(), gitee_feed, protected=gitee.feed_urls(github_feed))


def next_version(client, policy, requested=None):
    _, feed = client.feed()
    # Include GitHub drafts and partial releases as well as both local/Gitee state.
    github_highest = common.next_version(policy) - 1
    return gitee.choose_version(max(policy['versionCode'], github_highest), client.releases(), feed, requested)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--version', type=int)
    parser.add_argument('--cleanup-only', action='store_true', help='Keep the last two Gitee builds without building or changing GitHub')
    parser.add_argument('--resume', action='store_true', help='Reuse existing signed APKs, never rebuild')
    parser.add_argument('--dry-run', action='store_true', help='Validate local APKs without contacting either host')
    parser.add_argument('--token-file', type=Path, help='Override the home-relative Gitee token file')
    args = parser.parse_args()
    lock_dir = ROOT / 'build'
    lock_dir.mkdir(exist_ok=True)
    with (lock_dir / '.apk-upload.lock').open('a') as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise ValueError('Another APK publisher is running in this checkout')
        receipt = lock_dir / '.mirrored-debug-identity.json'
        if args.dry_run:
            identity = json.loads(receipt.read_text()) if receipt.exists() else None
            common.prepare(ROOT, ('debug',), build_identity=identity)
            print('Validated six local signed debug APKs; no network calls.')
            return
        if not gitee.REPOSITORY or gitee.REPOSITORY.count('/') != 1:
            raise ValueError('Set WUMING_GITEE_REPOSITORY to your own owner/repository before publishing')
        common.run('gh', 'auth', 'status', '--hostname', 'github.com')
        token = gitee.load_token(args.token_file)
        client = gitee.Gitee(token)
        if client.api()['private']:
            raise ValueError('Gitee update repository must be public')
        policy = json.loads((ROOT / 'updates.json').read_text())
        if args.cleanup_only:
            prune_old_apks(client, policy)
            return
        marker = lock_dir / '.mirrored-debug-built.json'
        identity = json.loads(receipt.read_text()) if args.resume and receipt.exists() else None
        if marker.exists():
            state = json.loads(marker.read_text())
            if state['code'] != policy['versionCode'] or (args.version and state['code'] != args.version):
                raise ValueError('Pending mirrored publication differs from requested/local version')
            identity = state.get('identity')
            if identity is None:
                raise ValueError('Pending build lacks its original identity; recover it before resuming')
            print(f'Resuming mirrored publication {state["code"]}.', flush=True)
        elif not args.resume:
            code = next_version(client, policy, args.version)
            identity = dict(versionCode=code, commit=common.run('git', '-C', str(ROOT), 'rev-parse', 'HEAD'),
                            stamp=common.version_stamp(ROOT))
            common.build_next_version(ROOT, ('debug',), common.MODES, next_code=code)
            if common.run('git', '-C', str(ROOT), 'rev-parse', 'HEAD') != identity['commit']:
                raise ValueError('Source commit changed during build; do not publish ambiguous artifacts')
            marker.write_text(json.dumps({'code': code, 'identity': identity}) + '\n')
        elif args.version and args.version != policy['versionCode']:
            raise ValueError('--resume version must match updates.json')
        if identity is not None:
            receipt.write_text(json.dumps(identity) + '\n')
        policy, channels = common.prepare(ROOT, ('debug',), build_identity=identity)
        publish_both(client, policy, channels)
        marker.unlink(missing_ok=True)
        print(f'Both hosts now serve debug version {policy["versionCode"]}.', flush=True)


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, subprocess.CalledProcessError, gitee.requests.RequestException) as error:
        if isinstance(error, gitee.requests.RequestException):
            detail = type(error).__name__
        elif isinstance(error, subprocess.CalledProcessError):
            detail = f'{error.cmd[0]} exited {error.returncode}: {(error.stderr or "").strip()}'
        else:
            detail = str(error)
        print(f'Mirrored publication failed: {detail}', file=sys.stderr)
        sys.exit(1)
