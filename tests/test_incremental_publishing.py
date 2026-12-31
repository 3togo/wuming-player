import base64
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location('updates', ROOT / 'scripts/publish-updates.py')
pub = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pub)


class PreviewTest(unittest.TestCase):
    def setUp(self):
        env = patch.dict(os.environ, {'WUMING_GITEE_REPOSITORY': ''})
        env.start()
        self.addCleanup(env.stop)
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.commit = 'a' * 40
        self.prefixes = list(map(pub.github_prefix, pub.PUBLIC_REPOSITORIES))
        self.base = self.root / 'previous.apk'
        directory = self.root / 'app/build/outputs/apk/leanbackArmeabi_v7a/verification'
        directory.mkdir(parents=True)
        self.apk = directory / 'leanback-armeabi_v7a-20261229aaaa.apk'
        shared = os.urandom(8192)
        for path in (self.base, self.apk):
            with zipfile.ZipFile(path, 'w') as archive:
                archive.writestr('same', shared)
                archive.writestr('change', path.name)
        self.previous = dict(pub.TV_ID, sha256=pub.checksum(self.base),
                             url=self.prefixes[0] + 'old/previous.apk')
        self.old = dict(code=686, channel='verification', schema=1, artifacts=[self.previous])
        (self.root / 'updates.json').write_text(json.dumps(dict(
            versionCode=657, versionName='6.4.5-preview.1', repository=pub.PUBLIC_REPOSITORIES[0])))
        self.events = []
        self.assets = {}
        self.live = None

    def api(self, path):
        if path.endswith('/commits/main'):
            return dict(sha=self.commit)
        if path.startswith(pub.TV_FEED):
            self.assertEqual(pub.TV_FEED + '?ref=main', path)
            return dict(sha='original', content=base64.b64encode(json.dumps(self.live or self.old).encode()))
        if path.endswith('?per_page=100&page=1'):
            tag = 'v6.4.5-player-preview.687'
            return [dict(id=1, tag_name=tag, prerelease=True, assets=[], target_commitish=self.commit)]
        self.assertTrue(path.endswith('/releases/1'))
        repo = path.split('/releases/')[0][6:]
        return dict(draft=True, assets=[dict(name=name, digest='sha256:' + pub.checksum(file),
                                             size=file.stat().st_size)
                                       for (owner, name), file in self.assets.items() if owner == repo])

    def command(self, *args, **kwargs):
        if args[0] == 'git':
            return '' if 'status' in args else self.commit
        if args[:3] == ('gh', 'release', 'upload'):
            file = Path(args[4])
            self.assets[args[-1], file.name] = file
        elif args[:3] == ('gh', 'release', 'edit'):
            return
        elif args[0] == 'curl':
            url = args[-1]
            name = url.split('/')[-1]
            repo = '/'.join(url.split('/')[3:5])
            self.events.append(name)
            file = self.base if name == 'previous.apk' else self.assets[repo, name]
            data = file.read_bytes()
            if (repo, file.suffix) in self.broken:
                data = b'corrupt'
            Path(args[-2]).write_bytes(data)
        else:
            self.assertEqual(('gh', 'api', pub.TV_FEED, '--method', 'PUT'), args[:5])
            body = json.loads(kwargs['input'])
            self.assertEqual(('original', 'main'), (body['sha'], body['branch']))
            self.live = json.loads(base64.b64decode(body['content']))
            self.events.append('feed')

    def publish(self, broken=(), live=True):
        self.broken = broken
        with patch.object(pub, 'api', self.api), patch.object(pub, 'run', self.command), \
                patch.object(pub, 'build_tools'), patch.object(pub, 'version_stamp', return_value='20261229aaaa'), \
                patch.object(pub, 'inspect', return_value=(687, '6.4.5-preview.1(20261229aaaa)', True)), \
                patch.object(subprocess, 'run') as gradle:
            pub.tv_preview(self.root, live)
            self.assertIn('-PwumingUploadVersionCode=687', gradle.call_args_list[0].args[0])
            return gradle.call_args_list

    def test_configured_gitee_mirror_runs_after_github_publication(self):
        with patch.dict(os.environ, {'WUMING_GITEE_REPOSITORY': 'fixture/updates'}):
            build, mirror = self.publish()
        self.assertTrue(mirror.args[0][1].endswith('/publish-gitee-updates.py'))
        self.assertEqual('--tv-preview', mirror.args[0][2])
        self.assertTrue(mirror.kwargs['check'])
        self.assertEqual(687, self.live['code'])

    def test_full_downloads_then_patches_then_feed(self):
        self.publish()
        self.assertEqual(['.apk', '.apk', '.apk', '.wmd', '.wmd', ''], [Path(e).suffix for e in self.events])
        row, = self.live['artifacts']
        self.assertEqual(687, self.live['code'])
        self.assertEqual(self.previous['sha256'], row['delta']['baseSha256'])
        self.assertEqual(pub.checksum(self.apk), row['sha256'])
        self.assertLess(row['delta']['size'], row['size'])
        self.assertEqual(1, len(row['delta']['mirrors']))
        self.assertEqual('feed', self.events[-1])

    def test_one_bad_patch_mirror(self):
        self.publish([(pub.PUBLIC_REPOSITORIES[0], '.wmd')])
        delta = self.live['artifacts'][0]['delta']
        self.assertTrue(delta['url'].startswith(self.prefixes[1]))
        self.assertEqual([], delta['mirrors'])

    def test_all_bad_patches_keep_full_apk(self):
        self.publish([(repo, '.wmd') for repo in pub.PUBLIC_REPOSITORIES])
        self.assertNotIn('delta', self.live['artifacts'][0])
        self.assertEqual(pub.checksum(self.apk), self.live['artifacts'][0]['sha256'])

    def test_bad_full_mirror_stops_publication(self):
        with self.assertRaisesRegex(ValueError, 'checksum'):
            self.publish([(pub.PUBLIC_REPOSITORIES[1], '.apk')])
        self.assertIsNone(self.live)

    def test_wrong_base_hash(self):
        self.previous['sha256'] = '0' * 64
        self.publish()
        self.assertNotIn('delta', self.live['artifacts'][0])

    def test_dry_run_never_writes_remote(self):
        self.publish(live=False)
        self.assertFalse(self.assets)
        self.assertIsNone(self.live)
        self.assertEqual(['previous.apk'], self.events)
        self.assertEqual(1, len(list(self.root.rglob('*.wmd'))))

    def test_incompatible_base_and_untrusted_url_are_skipped(self):
        for field in (*pub.TV_ID, 'url'):
            with self.subTest(field=field), patch.object(pub, 'download_checked') as download:
                old = dict(self.old, artifacts=[dict(self.previous, **{field: 'untrusted'})])
                manifest = dict(self.old, code=687, artifacts=[dict(pub.TV_ID)])
                pub.stage_deltas(old, manifest, [self.apk], self.prefixes, None)
                download.assert_not_called()
                self.assertNotIn('delta', manifest['artifacts'][0])

    def test_retry_preserves_metadata_but_rejects_replaced_apk(self):
        self.publish()
        row = self.live['artifacts'][0].copy()
        row.pop('delta')
        row.pop('size')
        retry = dict(self.live, artifacts=[row])
        pub.restore_delta_fields(self.live, retry)
        pub.validate_advance(self.live, retry)
        row['sha256'] = '0' * 64
        with self.assertRaises(ValueError):
            pub.validate_advance(self.live, retry)

    def test_generation_failure_still_publishes_full_apk(self):
        with patch.object(pub, 'generate_delta', side_effect=ValueError('Not smaller')):
            self.publish()
        self.assertNotIn('delta', self.live['artifacts'][0])
        self.assertFalse(any(name.endswith('.wmd') for name in self.events))

    def test_upload_failure_still_publishes_full_apk(self):
        original = pub.upload_github_assets

        def upload(repo, tag, channel, paths, *args):
            if paths[0].suffix == '.wmd':
                raise subprocess.TimeoutExpired('gh', 120)
            return original(repo, tag, channel, paths, *args)

        with patch.object(pub, 'upload_github_assets', upload):
            self.publish()
        self.assertNotIn('delta', self.live['artifacts'][0])
        self.assertEqual('feed', self.events[-1])

    def test_regular_release_patches_only_matching_variant(self):
        repo = pub.PUBLIC_REPOSITORIES[0]
        old = dict(self.old, channel='release', artifacts=[dict(self.previous, packageName=pub.PACKAGE)])
        rows = [dict(self.previous, mode=mode, abi=abi, packageName=pub.PACKAGE,
                     url=self.prefixes[0] + f'tag/{mode}-{abi}.apk', sha256=pub.checksum(self.apk))
                for mode in pub.MODES for abi in pub.ABIS]
        manifest = dict(channel='release', code=687, artifacts=rows)
        responses = [{'private': False, 'size': 1}, {'object': {'sha': 'head'}},
                     {'tree': {'sha': 'tree'}}, {'content': base64.b64encode(json.dumps(old).encode())},
                     {'sha': 'tree'}, {'sha': 'commit'}]
        self.broken = []
        with patch.object(pub, 'api', side_effect=responses) as api, \
                patch.object(pub, 'github_release', return_value={'assets': []}), \
                patch.object(pub, 'run', self.command):
            commit = pub.publish(dict(repository=repo, versionCode=687),
                                 {'release': ('tag', manifest, [self.apk] * len(rows))}, advance_feed=False)
            self.assertEqual(4, api.call_count)
            with patch.object(pub, 'run'):
                commit()
        entries = api.call_args_list[4].args[1]['tree']
        docs = {item['path']: json.loads(item['content']) for item in entries}
        matched = [a for a in docs['channels/player-release.json']['artifacts'] if 'delta' in a]
        self.assertEqual([('leanback', 'armeabi_v7a')], [(a['mode'], a['abi']) for a in matched])
        self.assertFalse(any('delta' in a for a in docs['channels/release.json']['artifacts']))

    def test_delayed_draft_is_created_only_once(self):
        draft = dict(id=1, prerelease=True, assets=[])
        with patch.object(pub, 'find_release', side_effect=[None, None, None, draft]), \
                patch.object(pub.time, 'sleep') as sleep, patch.object(pub, 'run') as run, \
                patch.object(pub, 'api', return_value=dict(draft=True, assets=[])):
            pub.github_release('owner/repo', 'tag', dict(artifacts=[]), [])
        self.assertEqual([1, 2], [call.args[0] for call in sleep.call_args_list])
        self.assertEqual(['create', 'edit'], [call.args[2] for call in run.call_args_list])

    def test_invisible_draft_stops_before_upload(self):
        with patch.object(pub, 'find_release', return_value=None), patch.object(pub.time, 'sleep') as sleep, \
                patch.object(pub, 'run') as run, self.assertRaisesRegex(ValueError, 'not visible'):
            pub.github_release('owner/repo', 'tag', dict(artifacts=[]), [])
        run.assert_called_once()
        self.assertEqual('create', run.call_args.args[2])
        self.assertEqual(4, sleep.call_count)
