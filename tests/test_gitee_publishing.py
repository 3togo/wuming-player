import importlib.util
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

spec = importlib.util.spec_from_file_location('gitee_publisher', Path(__file__).resolve().parents[1] / 'scripts/publish-gitee-updates.py')
publisher = importlib.util.module_from_spec(spec)
spec.loader.exec_module(publisher)


class GiteePublishingTest(unittest.TestCase):
    def setUp(self):
        repository = patch.object(publisher, 'REPOSITORY', 'fixture-owner/updates')
        repository.start()
        self.addCleanup(repository.stop)

    def test_unconfigured_public_publisher_never_reads_or_uses_a_token(self):
        import sys
        with tempfile.TemporaryDirectory() as directory, \
             patch.object(publisher, 'ROOT', Path(directory)), \
             patch.object(publisher, 'REPOSITORY', ''), \
             patch.object(sys, 'argv', ['publish-gitee-updates.py']), \
             patch.object(publisher, 'Gitee') as client:
            with self.assertRaisesRegex(ValueError, 'WUMING_GITEE_REPOSITORY'):
                publisher.main()
            client.assert_not_called()

    def test_load_token_expands_each_developers_home_and_respects_overrides(self):
        with tempfile.TemporaryDirectory() as directory:
            for name in ('developer-a', 'developer-b'):
                home = Path(directory) / name
                default_path = home / '.config/gitee/TV-updates/token.txt'
                default_path.parent.mkdir(parents=True)
                default_path.write_text(name + '\n')
                (home / 'override.txt').write_text('file-override')
                (home / 'explicit.txt').write_text('explicit-file')
                with patch.dict(os.environ, {'HOME': str(home)}, clear=True):
                    self.assertEqual(name, publisher.load_token())
                    os.environ['GITEE_TOKEN_FILE'] = '~/override.txt'
                    self.assertEqual('file-override', publisher.load_token())
                    self.assertEqual('explicit-file', publisher.load_token(Path('~/explicit.txt')))
                    os.environ['GITEE_TOKEN'] = 'environment-token'
                    self.assertEqual('environment-token', publisher.load_token())

    def test_multipart_write_preserves_length_and_allows_slow_uploads(self):
        client = publisher.Gitee('fixture-secret')
        url = 'https://gitee.com/api/v5/repos/fixture-owner/updates/releases/1/attach_files'
        request = publisher.requests.Request('POST', url, files={'file': ('test.apk', b'x'*100000)}).prepare()
        original = request.body
        with patch.object(publisher.requests.adapters.HTTPAdapter, 'send') as send:
            client.session.get_adapter(url).send(request, timeout=(30, 300))
            self.assertEqual((600, 300), send.call_args.kwargs['timeout'])
        self.assertEqual(str(len(original)), request.headers['Content-Length'])
        self.assertNotIn('Transfer-Encoding', request.headers)
        self.assertEqual(original, request.body.read(8192) + request.body.read())

    def test_api_error_reports_reason_without_exposing_token(self):
        client = publisher.Gitee('fixture-secret')
        response = Mock(ok=False, status_code=400)
        response.json.return_value = {'message': 'Rejected fixture-secret'}
        with patch.object(client.session, 'request', return_value=response):
            with self.assertRaises(ValueError) as error:
                client.api('/releases/1/attach_files', 'POST')
        self.assertIn('Rejected [redacted]', str(error.exception))
        self.assertNotIn('fixture-secret', str(error.exception))

    def test_version_includes_partial_releases_and_live_feed(self):
        releases = [{'tag_name': 'testing-654-debug-20260920abcd'}]
        self.assertEqual(655, publisher.choose_version(651, releases, {'code': 650}))
        self.assertEqual(657, publisher.choose_version(651, releases, {'code': 656}))
        with self.assertRaises(ValueError):
            publisher.choose_version(651, releases, {'code': 650}, 652)

    def publication(self, client, directory):
        paths, artifacts = [], []
        for mode in publisher.common.MODES:
            for abi in publisher.common.ABIS:
                apk = Path(directory) / f'{mode}-{abi}.apk'
                apk.write_bytes(b'APK')
                paths.append(apk)
                artifacts.append(dict(mode=mode, abi=abi, sha256='digest',
                    url=f'https://github.com/3togo/TV-updates/releases/download/tag/{apk.name}'))
        manifest = dict(code=652, artifacts=artifacts)
        client.feed.return_value = ({'sha': 'original'}, {'code': 650, 'artifacts': []})
        client.releases.return_value = [dict(tag_name='tag', id=1, prerelease=True,
            assets=[{'name': p.name} for p in paths])]
        return {'repository': '3togo/TV-updates', 'versionCode': 652}, {'debug': ('tag', manifest, paths)}

    def test_bad_existing_asset_never_advances_feed(self):
        with tempfile.TemporaryDirectory() as directory:
            client = Mock()
            policy, channels = self.publication(client, directory)
            with patch.object(publisher, 'verify_download', side_effect=ValueError('mismatch')):
                with self.assertRaises(ValueError):
                    publisher.publish(client, policy, channels)
            client.api.assert_not_called()

    def test_all_six_verified_before_feed_commit(self):
        with tempfile.TemporaryDirectory() as directory:
            client = Mock()
            policy, channels = self.publication(client, directory)
            with patch.object(publisher, 'verify_download') as verify:
                publisher.publish(client, policy, channels)
                self.assertEqual(6, verify.call_count)
                self.assertTrue(all(c.args[0].startswith('https://gitee.com/fixture-owner/updates/') for c in verify.call_args_list))
            self.assertEqual('PUT', client.api.call_args.args[1])
            self.assertEqual('original', client.api.call_args.kwargs['json']['sha'])

    def test_concurrent_feed_change_is_not_overwritten(self):
        with tempfile.TemporaryDirectory() as directory:
            client = Mock()
            policy, channels = self.publication(client, directory)
            client.feed.side_effect = [({'sha': 'original'}, {'code': 650, 'artifacts': []}), ({'sha': 'changed'}, {'code': 653})]
            with patch.object(publisher, 'verify_download'):
                with self.assertRaisesRegex(ValueError, 'changed during upload'):
                    publisher.publish(client, policy, channels)
            client.api.assert_not_called()


class TVMirrorTest(unittest.TestCase):
    def setUp(self):
        import base64
        import json
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.directory = Path(self.temp.name)
        self.client = Mock()
        self.tag = 'v1.2.3-player-preview.12'
        self.old = dict(schema=1, channel='verification', code=11,
                        artifacts=[dict(publisher.common.TV_ID, url='live.apk')])
        self.source = dict(schema=1, channel='verification', code=12,
                           artifacts=[dict(publisher.common.TV_ID, **self.metadata('tv.apk'),
                                           delta=self.metadata('tv-from-11.wmd'))])
        self.current = self.old
        self.events = []
        self.client.releases.return_value = [
            dict(id=i, prerelease=True, tag_name=f'v1.2.3-player-preview.{i}',
                 assets=[dict(name=name, browser_download_url=name) for name in names])
            for i, names in [(10, ['old.apk', 'old.wmd', 'notes.txt']),
                             (11, ['live.apk', 'live.wmd']), (12, ['tv-from-11.wmd'])]]
        self.client.pages.return_value = [dict(name='old.apk', id=41), dict(name='old.wmd', id=42)]

        def api(path, method='GET', **kw):
            if method == 'GET':
                return dict(sha='original', content=base64.b64encode(json.dumps(self.current).encode()))
            self.events.append((method, path))
            if method == 'PUT':
                self.assertEqual('original', kw['json']['sha'])
                self.current = json.loads(base64.b64decode(kw['json']['content']))
            elif method == 'POST':
                self.assertEqual('tv.apk', kw['files']['file'][0])

        self.client.api.side_effect = api
        for obj, attr, value in [
                (publisher, 'REPOSITORY', 'fixture-owner/updates'),
                (publisher.common, 'tv_feed', lambda: ('source', self.source)),
                (publisher.common, 'download_checked', lambda url, path, *_: path.write_bytes(b'abc')),
                (publisher, 'verify_download', lambda url, path, sha: self.events.append(('check', path.name)))]:
            change = patch.object(obj, attr, value)
            change.start()
            self.addCleanup(change.stop)

    def metadata(self, name):
        urls = [publisher.common.github_prefix(repo) + self.tag + '/' + name
                for repo in publisher.common.PUBLIC_REPOSITORIES]
        return dict(url=urls[0], mirrors=urls[1:], sha256='digest', size=3)

    def test_clean_before_upload_preserve_live_and_partial_patch_then_verify_before_feed(self):
        publisher.mirror_tv(self.client, self.directory)
        self.assertEqual([('DELETE', '/releases/10/attach_files/41'),
                          ('DELETE', '/releases/10/attach_files/42'),
                          ('POST', '/releases/12/attach_files'),
                          ('check', 'tv.apk'), ('check', 'tv-from-11.wmd'),
                          ('PUT', publisher.TV_PATH)], self.events)
        row, = self.current['artifacts']
        self.assertEqual(2, len(row['mirrors']))
        self.assertEqual(1, len(row['delta']['mirrors']))
        self.assertTrue(row['delta']['url'].startswith('https://gitee.com/'))
        self.assertTrue(self.source['artifacts'][0]['url'].startswith('https://github.com/'))

    def test_standalone_retry_keeps_previous_apk_and_patch(self):
        rows = self.client.releases()
        rows[2]['assets'].append(dict(name='tv.apk'))
        plan = publisher.retention_candidates(rows, 12, set(), 12)
        self.assertEqual(['old.apk', 'old.wmd'], [a['name'] for _, a in plan])

    def test_read_only_inventory_and_invalid_patch_do_not_mutate(self):
        publisher.mirror_tv(self.client, self.directory, dry_run=True)
        self.assertEqual([], self.events)
        self.source['artifacts'][0]['delta']['size'] = 9
        with self.assertRaisesRegex(ValueError, 'attachment mismatch'):
            publisher.mirror_tv(self.client, self.directory)
        self.assertEqual([], self.events)

    def test_failed_download_does_not_move_feed(self):
        with patch.object(publisher, 'verify_download', side_effect=ValueError('bad download')):
            with self.assertRaisesRegex(ValueError, 'bad download'):
                publisher.mirror_tv(self.client, self.directory)
        self.assertIs(self.old, self.current)

    def test_newer_release_or_unresolved_attachment_blocks_cleanup(self):
        rows = self.client.releases()
        rows.append(dict(id=13, tag_name='v1.2.3-player-preview.13', prerelease=True,
                         assets=[dict(name='future.apk')]))
        with self.assertRaisesRegex(ValueError, 'newer build'):
            publisher.mirror_tv(self.client, self.directory)
        rows.pop()
        self.client.pages.return_value.pop()
        with self.assertRaisesRegex(ValueError, 'unambiguously'):
            publisher.mirror_tv(self.client, self.directory)
        self.assertEqual([], self.events)

    def test_no_delta_still_publishes_full_apk(self):
        del self.source['artifacts'][0]['delta']
        self.client.releases.return_value.pop()
        self.client.releases.return_value.append(dict(id=12, tag_name=self.tag, prerelease=True, assets=[]))
        publisher.mirror_tv(self.client, self.directory)
        self.assertNotIn('delta', self.current['artifacts'][0])
        self.assertIn(('check', 'tv.apk'), self.events)
