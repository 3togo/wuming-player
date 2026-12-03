"""The spider JAR watcher reads structure without executing the artifact."""

import io
import contextlib
import hashlib
import os
from unittest import mock
import json
import pathlib
import struct
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / "scripts" / "depot"))
import jar_watch


def build_dex(strings, defined=None):
    """Build string/type/class-definition tables; references need not be defined."""
    descriptors = [value for value in strings if value.startswith("L") and value.endswith(";")]
    defined = descriptors if defined is None else defined
    header = bytearray(112)
    header[:8] = b"dex\n035\0"
    types_offset = 112 + len(strings) * 4
    classes_offset = types_offset + len(descriptors) * 4
    data_offset = classes_offset + len(defined) * 32
    payload = bytearray()
    offsets = []
    for value in strings:
        # DEX uses UTF-16 code units encoded in MUTF-8.
        utf16 = value.encode("utf-16-be")
        units = "".join(chr(int.from_bytes(utf16[i:i+2], "big")) for i in range(0, len(utf16), 2))
        encoded = units.encode("utf-8", "surrogatepass").replace(b"\0", b"\xc0\x80")
        offsets.append(data_offset + len(payload))
        length = len(utf16) // 2
        while length >= 128:
            payload.append((length & 127) | 128)
            length >>= 7
        payload += bytes([length]) + encoded + b"\0"
    struct.pack_into("<II", header, 0x38, len(strings), 112)
    struct.pack_into("<II", header, 0x40, len(descriptors), types_offset)
    struct.pack_into("<II", header, 0x60, len(defined), classes_offset)
    table = b"".join(struct.pack("<I", offset) for offset in offsets)
    types = b"".join(struct.pack("<I", strings.index(value)) for value in descriptors)
    classes = b"".join(struct.pack("<8I", descriptors.index(value), 1, 0xffffffff, 0, 0xffffffff, 0, 0, 0)
                       for value in defined)
    struct.pack_into("<III", header, 0x20, data_offset + len(payload), 112, 0x12345678)
    return bytes(header) + table + types + classes + bytes(payload)


def build_jar(entries):
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as archive:
        for name, payload in entries.items():
            archive.writestr(name, payload)
    return buffer.getvalue()


class PinParsingTest(unittest.TestCase):
    def test_plain_url_has_no_pin(self):
        self.assertEqual(jar_watch.split_pin("https://host/a.jar"),
                         ("https://host/a.jar", None, None))

    def test_md5_pin(self):
        self.assertEqual(jar_watch.split_pin("https://host/a.jar;md5;" + "A" * 32),
                         ("https://host/a.jar", "md5", "a" * 32))

    def test_sha256_pin_accepts_both_spellings(self):
        for spelling in ("sha256", "sha-256"):
            self.assertEqual(
                jar_watch.split_pin(f"https://host/a.jar;{spelling};" + "f" * 64),
                ("https://host/a.jar", "sha256", "f" * 64))

    def test_pin_ignores_trailing_noise(self):
        self.assertEqual(jar_watch.split_pin("https://host/a.jar;md5;" + "a" * 32 + ";extra")[1], "md5")


class ConfigParsingTest(unittest.TestCase):
    def test_html_is_rejected_with_its_head(self):
        with self.assertRaises(jar_watch.FetchError) as caught:
            jar_watch.parse_config(b"  <!DOCTYPE html><html>blocked</html>", "cfg")
        self.assertIn("HTML", str(caught.exception))

    def test_empty_body_is_rejected(self):
        with self.assertRaises(jar_watch.FetchError):
            jar_watch.parse_config(b"   ", "cfg")

    def test_relative_spider_is_resolved_against_the_config(self):
        document = {"spider": "jar/custom_spider.jar;md5;" + "a" * 32}
        url, algorithm, digest = jar_watch.resolve_spider(document, "https://host/tv")
        self.assertEqual(url, "https://host/jar/custom_spider.jar")
        self.assertEqual((algorithm, digest), ("md5", "a" * 32))

    def test_missing_spider_yields_nothing(self):
        self.assertEqual(jar_watch.resolve_spider({"sites": []}, "https://host/tv"),
                         (None, None, None))


class DexReadingTest(unittest.TestCase):
    def test_string_table_and_descriptors(self):
        dex = build_dex([
            "Lcom/github/catvod/spider/Quark;",
            "Lcom/github/catvod/spider/Pan115;",
            "hello",
        ])
        descriptors = jar_watch.dex_classes(dex)
        self.assertEqual(descriptors, {
            "com/github/catvod/spider/Quark",
            "com/github/catvod/spider/Pan115",
        })

    def test_non_dex_payload_is_rejected(self):
        with self.assertRaises(jar_watch.FetchError):
            jar_watch.dex_classes(b"PK\x03\x04not-a-dex")


class JarDescriptionTest(unittest.TestCase):
    def test_structure_classes_and_cloud_candidates(self):
        dex = build_dex([
            "Lcom/github/catvod/spider/Quark;",
            "Lcom/github/catvod/spider/Helper;",
            "Landroidx/media3/MediaController$$Lambda115;",
        ])
        payload = build_jar({
            "classes.dex": dex,
            "lib/arm64-v8a/libguard.so": b"\x7fELF" + b"\x00" * 32,
            "lib/armeabi-v7a/libguard.so": b"\x7fELF" + b"\x00" * 16,
        })
        described = jar_watch.describe_jar(payload, "test.jar")
        self.assertEqual(described["abi"], ["arm64-v8a", "armeabi-v7a"])
        self.assertEqual(described["dex_count"], 1)
        self.assertEqual(described["spider_classes"], [
            "com/github/catvod/spider/Helper",
            "com/github/catvod/spider/Quark",
        ])
        self.assertEqual(described["cloud_classes"], ["com/github/catvod/spider/Quark"])
        self.assertEqual(described["size"], len(payload))

    def test_non_zip_is_rejected(self):
        with self.assertRaises(jar_watch.FetchError):
            jar_watch.describe_jar(b"not a zip at all", "broken.jar")


class CloudHeuristicTest(unittest.TestCase):
    def test_numeric_name_needs_a_drive_word(self):
        self.assertTrue(jar_watch.is_cloud_class("com/github/catvod/spider/Pan115"))
        self.assertTrue(jar_watch.is_cloud_class("com/foo/Yun189Drive"))
        self.assertFalse(jar_watch.is_cloud_class(
            "androidx/media3/session/MediaControllerImplBase$$ExternalSyntheticLambda115"))

    def test_catvod_short_provider_names(self):
        for name in ("com/github/catvod/spider/Pan",
                     "com/github/catvod/spider/Pan$KeyValueData",
                     "com/github/catvod/spider/YpanSo",
                     "com/github/catvod/spider/BpanSo",
                     "com/github/catvod/spider/Cloud_ali",
                     "com/github/catvod/spider/Cloud_uc",
                     "com/github/catvod/spider/MyDrive"):
            self.assertTrue(jar_watch.is_cloud_class(name), name)

    def test_short_name_rules_do_not_swallow_programme_classes(self):
        for name in ("com/github/catvod/spider/merge/Japan$1",
                     "com/github/catvod/spider/Panda",
                     "com/github/catvod/parser/Company"):
            self.assertFalse(jar_watch.is_cloud_class(name), name)

    def test_known_provider_names(self):
        for name in ("com/github/catvod/spider/Quark",
                     "com/github/catvod/spider/AliYun",
                     "com/foo/OpenDriveProvider"):
            self.assertTrue(jar_watch.is_cloud_class(name))


class DiffTest(unittest.TestCase):
    def snapshot(self, **overrides):
        base = {
            "captured_at": "2026-12-01T00:00:00+00:00",
            "sha256": "a" * 64, "size": 1000,
            "abi": ["arm64-v8a"], "native": {"lib/arm64-v8a/libguard.so": "ff"},
            "class_count": 10,
            "spider_classes": ["com/github/catvod/spider/Quark"],
            "cloud_classes": ["com/github/catvod/spider/Quark"],
        }
        base.update(overrides)
        return base

    def test_identical_artifact_produces_no_bullets(self):
        self.assertEqual(jar_watch.diff_snapshots(self.snapshot(), self.snapshot()), [])

    def test_rebuild_reports_size_abi_and_classes(self):
        current = self.snapshot(
            sha256="b" * 64, size=1200, abi=["arm64-v8a", "armeabi-v7a"],
            native={"lib/arm64-v8a/libguard.so": "00", "lib/armeabi-v7a/libguard.so": "01"},
            class_count=12,
            spider_classes=["com/github/catvod/spider/Quark",
                            "com/github/catvod/spider/Baidu"],
            cloud_classes=["com/github/catvod/spider/Quark",
                           "com/github/catvod/spider/Baidu"],
        )
        joined = "\n".join(jar_watch.diff_snapshots(self.snapshot(), current))
        self.assertIn("Artifact changed", joined)
        self.assertIn("+200 bytes", joined)
        self.assertIn("ABI added**: armeabi-v7a", joined)
        self.assertIn("Native library rebuilt", joined)
        self.assertIn("CatVod class added: `com/github/catvod/spider/Baidu`", joined)
        self.assertIn("Cloud-drive class added", joined)

    def test_repackaging_without_structure_still_reports_bytes(self):
        current = self.snapshot(sha256="c" * 64)
        bullets = jar_watch.diff_snapshots(self.snapshot(), current)
        self.assertIn("no structural difference", "\n".join(bullets))


class RegistryTest(unittest.TestCase):
    def test_roundtrip_keeps_history(self):
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory) / "demo.json"
            jar_watch.save_registry(path, "demo", [DiffTest().snapshot(), DiffTest().snapshot(sha256="b" * 64)])
            self.assertEqual([entry["sha256"] for entry in jar_watch.load_registry(path)],
                             ["a" * 64, "b" * 64])

    def test_corrupt_registry_is_rejected_without_losing_history(self):
        with tempfile.TemporaryDirectory() as directory:
            self.assertEqual(jar_watch.load_registry(pathlib.Path(directory) / "none.json"), [])
            broken = pathlib.Path(directory) / "broken.json"
            broken.write_text("{not json", encoding="utf-8")
            with self.assertRaises(jar_watch.FetchError):
                jar_watch.load_registry(broken)
            self.assertEqual(broken.read_text(), "{not json")


def write_cache_entry(cache, artifact_sha, abi, class_names, mtime):
    """Mirror one desktop guarded-preparation cache entry."""
    entry = pathlib.Path(cache) / artifact_sha / abi / "prepared-v2-native-d2j-2.4"
    entry.mkdir(parents=True, exist_ok=True)
    payload = build_jar({
        "classes.dex": build_dex(["L" + name + ";" for name in class_names]),
        f"lib/{abi}/libguard.so": b"\x7fELF" + b"\x00" * 32,
    })
    (entry / "spider.jar").write_bytes(payload)
    (entry / "metadata.properties").write_text(
        "#TVBox guarded spider preparation cache\n"
        f"abi={abi}\npackageSha256={artifact_sha}\nartifactSha256={hashlib.sha256(payload).hexdigest()}\n"
        "guardDataSha256=deadbeef\nclassCount=" + str(len(class_names)) + "\n",
        encoding="utf-8")
    timestamp = mtime
    os.utime(entry / "metadata.properties", (timestamp, timestamp))
    return entry


class CacheScanTest(unittest.TestCase):
    def test_discovery_orders_by_capture_and_reads_metadata(self):
        with tempfile.TemporaryDirectory() as directory:
            write_cache_entry(directory, "a" * 64, "armeabi-v7a",
                              ["com/github/catvod/spider/Quark"], 1_700_000_000)
            write_cache_entry(directory, "b" * 64, "armeabi-v7a",
                              ["com/github/catvod/spider/Quark",
                               "com/github/catvod/spider/Pan"], 1_700_100_000)
            found = jar_watch.discover_cache(pathlib.Path(directory))
            self.assertEqual([entry["package_sha256"] for entry in found], ["a" * 64, "b" * 64])
            self.assertEqual(found[0]["abi"], "armeabi-v7a")
            self.assertEqual(found[0]["guard_sha256"], "deadbeef")

    def test_shared_abi_prefers_the_series_with_most_versions(self):
        entries = [{"abi": "armeabi-v7a", "artifact_sha256": "a"},
                   {"abi": "armeabi-v7a", "artifact_sha256": "b"},
                   {"abi": "arm64-v8a", "artifact_sha256": "c"}]
        self.assertEqual(jar_watch.shared_abi(entries, None), "armeabi-v7a")
        self.assertEqual(jar_watch.shared_abi(entries, "arm64-v8a"), "arm64-v8a")

    def test_scan_records_every_version_and_reports_change(self):
        with tempfile.TemporaryDirectory() as directory:
            cache = pathlib.Path(directory) / "cache"
            write_cache_entry(cache, "a" * 64, "armeabi-v7a",
                              ["com/github/catvod/spider/Quark"], 1_700_000_000)
            write_cache_entry(cache, "b" * 64, "armeabi-v7a",
                              ["com/github/catvod/spider/Quark",
                               "com/github/catvod/spider/JumiTv"], 1_700_100_000)
            code = jar_watch.main([
                "--cache", str(cache), "--label", "scan",
                "--registry", str(pathlib.Path(directory) / "reg"),
                "--out", str(pathlib.Path(directory) / "out"),
            ])
            self.assertEqual(code, 10)
            registry = jar_watch.load_registry(pathlib.Path(directory) / "reg" / "scan.json")
            self.assertEqual(len(registry), 2)
            self.assertEqual(registry[-1]["class_source"], "dex")


class ChurnSummaryTest(unittest.TestCase):
    def test_classification_groups(self):
        self.assertEqual(jar_watch.classify_class("com/github/catvod/spider/merge/CT$B"), "merge")
        self.assertEqual(jar_watch.classify_class("com/github/catvod/parser/اخﺡﻡ"), "parser")
        self.assertEqual(jar_watch.classify_class("com/github/catvod/spider/i"), "obfuscated")
        self.assertEqual(jar_watch.classify_class("com/github/catvod/spider/JumiTv$1"), "business")

    def test_summary_names_business_additions_only(self):
        previous = {"size": 100, "class_count": 2,
                    "spider_classes": ["com/github/catvod/spider/Old"]}
        current = {"size": 120, "class_count": 4,
                   "spider_classes": ["com/github/catvod/spider/JumiTv",
                                      "com/github/catvod/spider/merge/ZZ$1",
                                      "com/github/catvod/spider/xy"]}
        joined = "\n".join(jar_watch.summarize_change(previous, current))
        self.assertIn("+20", joined)
        self.assertIn("JumiTv", joined)
        self.assertIn("merge", joined)
        self.assertIn("obfuscated", joined)


class DexDefinitionReviewTest(unittest.TestCase):
    def test_references_do_not_count_as_defined_classes(self):
        own = 'Lcom/github/catvod/spider/Own;'
        referenced = 'Lcom/github/catvod/spider/Quark;'
        snapshot = jar_watch.describe_jar(build_jar({'classes.dex': build_dex([own, referenced], [own])}), 'fixture')
        self.assertEqual(snapshot['class_count'], 1)
        self.assertEqual(snapshot['spider_classes'], [own[1:-1]])
        self.assertEqual(snapshot['cloud_classes'], [])

    def test_multidex_and_class_entries_are_all_counted(self):
        snapshot = jar_watch.describe_jar(build_jar({
            'classes.dex': build_dex(['Lone/One;']),
            'classes10.dex': build_dex(['Ltwo/Two;']),
            'three/Three.class': b'not executable',
        }), 'fixture')
        self.assertEqual(snapshot['class_count'], 3)
        self.assertEqual(snapshot['dex_count'], 2)
        self.assertEqual(snapshot['class_source'], 'dex-and-class-entries')

    def test_mutf8_supplementary_class_name_is_preserved(self):
        name = 'Lexample/\U00010400Class;'
        self.assertEqual(jar_watch.dex_classes(build_dex([name])), {name[1:-1]})

    def test_bad_tables_and_unsupported_dex_are_not_an_empty_class_set(self):
        good = build_dex(['Lexample/Own;'])
        for offset, value in ((0x38, 0xffffffff), (0x64, len(good)), (0x40, 0), (0x24, 120)):
            broken = bytearray(good)
            struct.pack_into('<I', broken, offset, value)
            with self.subTest(offset=offset), self.assertRaises(jar_watch.FetchError):
                jar_watch.describe_jar(build_jar({'classes.dex': bytes(broken)}), 'bad')
        unsupported = good[:4] + b'041\0' + good[8:]
        with self.assertRaises(jar_watch.FetchError):
            jar_watch.dex_classes(unsupported)

    def test_archive_expansion_is_rejected_before_entries_are_read(self):
        payload = build_jar({'lib/arm64-v8a/big.so': b'a' * 1000})
        with mock.patch.object(jar_watch, 'MAX_EXPANDED_BYTES', 999), \
                mock.patch.object(zipfile.ZipFile, 'read', side_effect=AssertionError('unbounded read')):
            with self.assertRaises(jar_watch.FetchError):
                jar_watch.describe_jar(payload, 'fixture')

    def test_same_length_bytecode_change_is_not_called_repackaging_only(self):
        previous = jar_watch.build_snapshot('a', None, None, None, None,
                                            build_jar({'a/A.class': b'code1'}), 'a')
        current = jar_watch.build_snapshot('a', None, None, None, None,
                                           build_jar({'a/A.class': b'code2'}), 'b')
        report = '\n'.join(jar_watch.diff_snapshots(previous, current))
        self.assertIn('bytecode or resources may still have changed', report)
        self.assertNotIn('repackaging, signing block or comment change only', report)


class WatcherCliFixture(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = pathlib.Path(self.temp.name)
        self.jar = self.root / 'input.jar'
        self.jar.write_bytes(build_jar({'com/github/catvod/spider/Pan.class': b'opaque'}))
        self.registry = self.root / 'registry'
        self.out = self.root / 'reports'
        self.common = ['--label', 'fixture', '--registry', str(self.registry), '--out', str(self.out)]

    def run_cli(self, *args):
        stdout, stderr = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
            code = jar_watch.main([*self.common, *args])
        return code, stdout.getvalue(), stderr.getvalue()

    def saved_bytes(self):
        return {str(p.relative_to(self.root)): p.read_bytes() for p in self.root.rglob('*') if p.is_file()}


class WatcherCliReviewTest(WatcherCliFixture):
    def test_no_save_creates_neither_registry_nor_report(self):
        code, stdout, _ = self.run_cli('--jar', str(self.jar), '--no-save', '--json')
        self.assertEqual(code, 0)
        self.assertEqual(json.loads(stdout)['class_count'], 1)
        self.assertFalse(self.registry.exists())
        self.assertFalse(self.out.exists())

    def test_cli_entry_point_supports_read_only_mode(self):
        import subprocess
        result = subprocess.run([sys.executable, '-B', jar_watch.__file__, *self.common,
                                 '--jar', str(self.jar), '--no-save', '--json'],
                                capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout)['cloud_classes'], ['com/github/catvod/spider/Pan'])
        self.assertFalse(self.out.exists())

    def test_rapid_runs_have_unique_immutable_reports(self):
        self.assertEqual(self.run_cli('--jar', str(self.jar))[0], 0)
        saved = self.saved_bytes()
        self.assertEqual(self.run_cli('--jar', str(self.jar))[0], 0)
        self.assertEqual(len(list(self.out.glob('fixture/*/report.md'))), 2)
        for name, value in saved.items():
            if not name.startswith('registry/'):
                self.assertEqual((self.root / name).read_bytes(), value)

    def test_changed_jar_has_exit_10_and_missing_or_corrupt_input_preserves_history(self):
        self.assertEqual(self.run_cli('--jar', str(self.jar))[0], 0)
        self.jar.write_bytes(build_jar({'com/github/catvod/spider/Baidu.class': b'opaque'}))
        self.assertEqual(self.run_cli('--jar', str(self.jar))[0], 10)
        previous = (self.registry / 'fixture.json').read_bytes()
        self.jar.write_bytes(b'not a jar')
        code, _, stderr = self.run_cli('--jar', str(self.jar))
        self.assertEqual(code, 2)
        self.assertNotIn('Traceback', stderr)
        self.assertEqual((self.registry / 'fixture.json').read_bytes(), previous)

    def test_corrupt_or_unsupported_registry_is_preserved(self):
        self.registry.mkdir()
        path = self.registry / 'fixture.json'
        for payload in ('{bad', '[]', '{"snapshots":[]}', '{"version":1,"snapshots":[1]}'):
            path.write_text(payload)
            code, _, _ = self.run_cli('--jar', str(self.jar))
            self.assertEqual(code, 2)
            self.assertEqual(path.read_text(), payload)
            self.assertFalse(self.out.exists())

    def test_pin_failure_preserves_registry_and_reports(self):
        self.assertEqual(self.run_cli('--jar', str(self.jar))[0], 0)
        config = self.root / 'config.json'
        config.write_text(json.dumps({'spider': 'input.jar;sha256;' + '0' * 64}))
        before = self.saved_bytes()
        code, _, _ = self.run_cli('--config-file', str(config))
        self.assertEqual(code, 3)
        self.assertEqual(self.saved_bytes(), before)

    def test_invalid_or_empty_pin_fails_before_artifact_fetch(self):
        config = self.root / 'config.json'
        for pin in (';md5;', ';sha256;short', ';sha1;' + 'a' * 40, ';md5'):
            with self.subTest(pin=pin):
                config.write_text(json.dumps({'spider': 'https://media.invalid/a.jar' + pin}))
                with mock.patch.object(jar_watch, 'fetch', side_effect=AssertionError('must not fetch')):
                    self.assertEqual(self.run_cli('--config-file', str(config))[0], 2)
                self.assertFalse(self.registry.exists())

    def test_local_configuration_resolves_relative_jar_and_verifies_pin(self):
        config = self.root / 'config.json'
        digest = hashlib.sha256(self.jar.read_bytes()).hexdigest()
        config.write_text(json.dumps({'spider': 'input.jar;sha256;' + digest}))
        code, _, _ = self.run_cli('--config-file', str(config))
        self.assertEqual(code, 0)
        self.assertEqual(jar_watch.load_registry(self.registry / 'fixture.json')[-1]['sha256'], digest)

    def test_conflicting_inputs_and_invalid_timeout_are_parser_errors(self):
        for args in [('--jar', str(self.jar), '--cache', str(self.root)),
                     ('--jar', str(self.jar), '--timeout', 'nan'),
                     ('--jar', str(self.jar), '--timeout', '0'),
                     ('--jar', str(self.jar), '--abi', 'arm64-v8a')]:
            with self.subTest(args=args), self.assertRaises(SystemExit) as caught:
                self.run_cli(*args)
            self.assertEqual(caught.exception.code, 2)
        self.assertFalse(self.registry.exists())

    def test_existing_registry_lock_blocks_overlapping_writes(self):
        self.registry.mkdir()
        (self.registry / 'fixture.lock').mkdir()
        code, _, stderr = self.run_cli('--jar', str(self.jar))
        self.assertEqual(code, 2)
        self.assertIn('registry lock', stderr)
        self.assertFalse(self.out.exists())
        self.assertTrue((self.registry / 'fixture.lock').is_dir())

    def test_signed_locators_are_not_recorded_or_printed(self):
        locator = 'https://user:password@media.invalid/a.jar?signature=secret#private'
        snapshot = jar_watch.build_snapshot('x', locator, locator, None, None, self.jar.read_bytes(), locator)
        text = json.dumps(snapshot) + jar_watch.render_report('x', snapshot, [], None)
        for value in ('password', 'signature', 'secret', '#private'):
            self.assertNotIn(value, text)

    def test_download_read_is_bounded_and_html_errors_do_not_leak_body(self):
        response = mock.MagicMock()
        response.__enter__.return_value = response
        response.read.return_value = b'a' * 11
        with mock.patch.object(jar_watch.urllib.request, 'urlopen', return_value=response):
            with self.assertRaises(jar_watch.FetchError):
                jar_watch.fetch('https://media.invalid/a.jar', 1, limit=10)
        response.read.assert_called_once_with(11)
        error = jar_watch.urllib.error.HTTPError('https://media.invalid/a.jar?secret=value', 403,
                                               'Forbidden', {}, io.BytesIO(b'private-response'))
        with mock.patch.object(jar_watch.urllib.request, 'urlopen', side_effect=error):
            with self.assertRaises(jar_watch.FetchError) as caught:
                jar_watch.fetch(error.url, 1)
        self.assertNotIn('secret', str(caught.exception))
        self.assertNotIn('private-response', str(caught.exception))

    def test_crc_failure_is_an_operational_error_not_a_traceback(self):
        marker = b'ELF-corrupt-this-body'
        payload = build_jar({'lib/arm64-v8a/guard.so': marker})
        self.jar.write_bytes(payload.replace(marker, b'ELF-corrupt-this-bodZ', 1))
        code, _, stderr = self.run_cli('--jar', str(self.jar))
        self.assertEqual(code, 2)
        self.assertNotIn('Traceback', stderr)
        self.assertFalse(self.registry.exists())

    def test_corrupted_compressed_member_does_not_escape_cli(self):
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, 'w', compression=zipfile.ZIP_DEFLATED) as archive:
            archive.writestr('lib/arm64-v8a/guard.so', b'ELF' + b'x' * 1000)
        payload = bytearray(buffer.getvalue())
        name_size, extra_size = struct.unpack_from('<HH', payload, 26)
        start = 30 + name_size + extra_size
        payload[start] = (payload[start] & 0xf8) | 7  # Invalid DEFLATE block type.
        self.jar.write_bytes(payload)
        code, _, stderr = self.run_cli('--jar', str(self.jar))
        self.assertEqual(code, 2)
        self.assertNotIn('Traceback', stderr)
        self.assertFalse(self.registry.exists())

    def test_registry_write_failure_preserves_previous_file(self):
        self.assertEqual(self.run_cli('--jar', str(self.jar))[0], 0)
        previous = (self.registry / 'fixture.json').read_bytes()
        atomic = jar_watch.atomic_write_json
        def fail_registry(path, value):
            if path.parent == self.registry:
                raise PermissionError('fixture')
            return atomic(path, value)
        with mock.patch.object(jar_watch, 'atomic_write_json', side_effect=fail_registry):
            self.assertEqual(self.run_cli('--jar', str(self.jar))[0], 2)
        self.assertEqual((self.registry / 'fixture.json').read_bytes(), previous)
        self.assertFalse((self.registry / 'fixture.lock').exists())

    def test_redirected_config_resolves_jar_from_final_url(self):
        import http.server
        import threading
        payload = self.jar.read_bytes()
        requests = []
        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                requests.append(self.path)
                if self.path == '/start':
                    self.send_response(302)
                    self.send_header('Location', '/nested/config.json')
                    self.end_headers()
                    return
                if self.path == '/nested/config.json':
                    body = json.dumps({'spider': 'artifact.jar;sha256;' + hashlib.sha256(payload).hexdigest()}).encode()
                elif self.path == '/nested/artifact.jar':
                    body = payload
                else:
                    self.send_error(404)
                    return
                self.send_response(200)
                self.send_header('Content-Length', str(len(body)))
                self.end_headers()
                self.wfile.write(body)
            def log_message(self, *args):
                pass
        server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            opener = jar_watch.urllib.request.build_opener(jar_watch.urllib.request.ProxyHandler({}))
            with mock.patch.object(jar_watch.urllib.request, 'urlopen', side_effect=opener.open):
                code, _, stderr = self.run_cli('--config', f'http://127.0.0.1:{server.server_port}/start')
            self.assertEqual(code, 0, stderr)
            self.assertEqual(requests, ['/start', '/nested/config.json', '/nested/artifact.jar'])
        finally:
            server.shutdown()
            server.server_close()
            thread.join(timeout=5)


class CacheHistoryReviewTest(WatcherCliFixture):
    def setUp(self):
        super().setUp()
        self.cache = self.root / 'cache'
        self.first = write_cache_entry(self.cache, 'a' * 64, 'armeabi-v7a',
                                       ['com/github/catvod/spider/Pan'], 1700000000)
        self.second = write_cache_entry(self.cache, 'b' * 64, 'armeabi-v7a',
                                        ['com/github/catvod/spider/Pan', 'com/github/catvod/spider/Other'], 1700100000)

    def test_repeat_cache_scan_is_not_a_new_change(self):
        write_cache_entry(self.cache, "c" * 64, "armeabi-v7a",
                          ["com/github/catvod/spider/Pan", "com/github/catvod/spider/Third"], 1700200000)
        self.assertEqual(self.run_cli('--cache', str(self.cache))[0], 10)
        saved = self.saved_bytes()
        self.assertEqual(self.run_cli('--cache', str(self.cache))[0], 0)
        self.assertEqual(self.saved_bytes(), saved)
        snapshots = jar_watch.load_registry(self.registry / 'fixture.json')
        self.assertEqual([s['package_sha256'] for s in snapshots], ['a' * 64, 'b' * 64, 'c' * 64])
        self.assertEqual(snapshots[0]['abi'], ['armeabi-v7a'])
        self.assertEqual(snapshots[0]['prepared_abi'], 'armeabi-v7a')

    def test_read_only_cache_scan_compares_versions_without_writing(self):
        code, stdout, _ = self.run_cli('--cache', str(self.cache), '--no-save', '--json')
        self.assertEqual(code, 10)
        self.assertEqual(len(json.loads(stdout)), 2)
        self.assertFalse(self.registry.exists())
        self.assertFalse(self.out.exists())

    def test_one_bad_cache_entry_prevents_partial_history_or_reports(self):
        self.second.joinpath('spider.jar').write_bytes(build_jar({'x/X.class': b'changed'}))
        self.assertEqual(self.run_cli('--cache', str(self.cache))[0], 3)
        self.assertFalse(self.out.exists())
        self.assertFalse((self.registry / 'fixture.json').exists())

    def test_cache_abi_history_cannot_be_silently_reused_for_another_abi(self):
        self.assertEqual(self.run_cli('--cache', str(self.cache))[0], 10)
        write_cache_entry(self.cache, 'c' * 64, 'arm64-v8a', ['com/github/catvod/spider/Pan'], 1700200000)
        before = self.saved_bytes()
        self.assertEqual(self.run_cli('--cache', str(self.cache), '--abi', 'arm64-v8a')[0], 2)
        self.assertEqual(self.saved_bytes(), before)

    def test_source_package_digest_case_does_not_create_a_new_identity(self):
        entry = jar_watch.discover_cache(self.cache)[0]
        first = jar_watch.cache_snapshot('fixture', entry)
        entry['package_sha256'] = entry['package_sha256'].upper()
        same = jar_watch.cache_snapshot('fixture', entry)
        self.assertEqual(jar_watch.snapshot_identity(first), jar_watch.snapshot_identity(same))

    def test_importing_an_older_observation_keeps_history_chronological(self):
        self.assertEqual(self.run_cli('--cache', str(self.cache))[0], 10)
        write_cache_entry(self.cache, '0' * 64, 'armeabi-v7a',
                          ['com/github/catvod/spider/Older'], 1699900000)
        self.assertEqual(self.run_cli('--cache', str(self.cache))[0], 10)
        snapshots = jar_watch.load_registry(self.registry / 'fixture.json')
        self.assertEqual([s['package_sha256'] for s in snapshots], ['0' * 64, 'a' * 64, 'b' * 64])
        self.assertEqual(self.run_cli('--cache', str(self.cache))[0], 0)

    def test_preparation_duplicates_do_not_bias_default_abi_selection(self):
        entries = [{'abi': 'arm64-v8a', 'artifact_sha256': 'a'},
                   {'abi': 'arm64-v8a', 'artifact_sha256': 'a'},
                   {'abi': 'arm64-v8a', 'artifact_sha256': 'a'},
                   {'abi': 'armeabi-v7a', 'artifact_sha256': 'b'},
                   {'abi': 'armeabi-v7a', 'artifact_sha256': 'c'}]
        self.assertEqual(jar_watch.shared_abi(entries, None), 'armeabi-v7a')

    def test_native_and_guard_changes_are_not_hidden_by_identical_jar_bytes(self):
        self.second.joinpath('spider.jar').write_bytes(self.first.joinpath('spider.jar').read_bytes())
        for index, entry in enumerate((self.first, self.second)):
            guard, native = b'guard' + bytes([index]), b'native' + bytes([index])
            entry.joinpath('guard.so').write_bytes(native)
            entry.joinpath('ftyshinidie.guard').write_bytes(guard)
            metadata = ('abi=armeabi-v7a\nhasRuntimeAssets=true\n'
                        f'artifactSha256={hashlib.sha256(self.first.joinpath("spider.jar").read_bytes()).hexdigest()}\n'
                        f'guardDataSha256={hashlib.sha256(guard).hexdigest()}\n'
                        f'nativeLibrarySha256={hashlib.sha256(native).hexdigest()}\n')
            entry.joinpath('metadata.properties').write_text(metadata)
            os.utime(entry / 'metadata.properties', (1700000000 + index, 1700000000 + index))
        code, stdout, _ = self.run_cli('--cache', str(self.cache))
        self.assertEqual(code, 10)
        self.assertIn('Guard data digest changed', stdout)
        snapshots = jar_watch.load_registry(self.registry / 'fixture.json')
        self.assertEqual(snapshots[0]['sha256'], snapshots[1]['sha256'])
        self.assertNotEqual(snapshots[0]['guard_sha256'], snapshots[1]['guard_sha256'])
        self.assertIn('Guard data digest changed', '\n'.join(jar_watch.diff_snapshots(*snapshots)))


if __name__ == "__main__":
    unittest.main()
