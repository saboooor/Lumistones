import json
import io
import hashlib
from unittest.mock import patch
import base64
import zipfile
import tempfile
import subprocess
import sys
import unittest
from pathlib import Path
import yaml
from blockbench_model import export_model, import_model, matrix, texture, download_client


class ConverterTests(unittest.TestCase):
    def test_download_verifies_and_reuses_cached_client_offline(self):
        data = b'client contents'
        metadata = {'url': 'https://example.test/client.jar', 'size': len(data), 'sha1': hashlib.sha1(data).hexdigest()}
        manifest = {'versions': [{'id': '1.21.10', 'url': 'https://example.test/version.json'}]}
        with tempfile.TemporaryDirectory() as folder:
            responses = [io.BytesIO(json.dumps(manifest).encode()), io.BytesIO(json.dumps({'downloads': {'client': metadata}}).encode()), io.BytesIO(data)]
            with patch('blockbench_model.urllib.request.urlopen', side_effect=responses) as fetch:
                jar = download_client(cache=folder)
                self.assertEqual(data, jar.read_bytes())
                self.assertEqual(3, fetch.call_count)
            with patch('blockbench_model.urllib.request.urlopen', side_effect=AssertionError('Cache should work offline')):
                self.assertEqual(jar, download_client(cache=folder))

    def test_corrupt_download_does_not_replace_client_or_leave_partial_file(self):
        manifest = {'versions': [{'id': '1.21.10', 'url': 'https://example.test/version.json'}]}
        metadata = {'url': 'https://example.test/client.jar', 'size': 4, 'sha1': hashlib.sha1(b'good').hexdigest()}
        with tempfile.TemporaryDirectory() as folder:
            jar = Path(folder) / 'minecraft-1.21.10-client.jar'
            jar.write_bytes(b'previous')
            responses = [io.BytesIO(json.dumps(manifest).encode()), io.BytesIO(json.dumps({'downloads': {'client': metadata}}).encode()), io.BytesIO(b'bad!')]
            with patch('blockbench_model.urllib.request.urlopen', side_effect=responses), self.assertRaises(ValueError):
                download_client(cache=folder)
            self.assertEqual(b'previous', jar.read_bytes())
            self.assertFalse(jar.with_suffix('.jar.part').exists())

    def test_texture_reads_client_assets_and_folder_overrides(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            archive = root / 'client.jar'
            vanilla = base64.b64decode(texture('STONE').split(',', 1)[1])
            override = base64.b64decode(texture('SEA_LANTERN').split(',', 1)[1])
            with zipfile.ZipFile(archive, 'w') as jar:
                jar.writestr('assets/minecraft/textures/block/stone.png', vanilla)
            self.assertEqual(vanilla, base64.b64decode(texture('STONE', client_jar=archive).split(',', 1)[1]))
            (root / 'stone.png').write_bytes(override)
            self.assertEqual(override, base64.b64decode(texture('STONE', textures_dir=root, client_jar=archive).split(',', 1)[1]))

    def test_export_reuses_and_closes_archive_with_distinct_block_and_item_textures(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            source, target, archive = root / 'model.yml', root / 'model.bbmodel', root / 'client.jar'
            parts = {'one': {'material': 'STONE'}, 'two': {'material': 'STONE', 'type': 'item'},
                     'three': {'material': 'DIRT', 'type': 'item'}, 'four': {'material': 'STONE'}}
            source.write_text(yaml.safe_dump({'parts': parts}, sort_keys=False))
            with zipfile.ZipFile(archive, 'w') as jar:
                jar.writestr('assets/minecraft/textures/block/stone.png', b'block')
                jar.writestr('assets/minecraft/textures/item/stone.png', b'item')
                jar.writestr('assets/minecraft/textures/block/dirt.png', b'fallback')
            reader = zipfile.ZipFile(archive)
            with patch('blockbench_model.zipfile.ZipFile', return_value=reader) as opened:
                export_model(source, target, client_jar=archive)
            opened.assert_called_once_with(archive)
            self.assertIsNone(reader.fp)
            model = json.loads(target.read_text())
            self.assertEqual([b'block', b'item', b'fallback'],
                             [base64.b64decode(t['source'].split(',', 1)[1]) for t in model['textures']])
            self.assertEqual([0, 1, 2, 0], [e['faces']['north']['texture'] for e in model['elements']])

    def test_export_skips_archive_when_overrides_cover_all_parts(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            source, target = root / 'model.yml', root / 'model.bbmodel'
            source.write_text(yaml.safe_dump({'parts': {'base': {'material': 'STONE'}}}))
            (root / 'stone.png').write_bytes(b'override')
            export_model(source, target, textures_dir=root, client_jar=root / 'missing.jar')
            data = json.loads(target.read_text())['textures'][0]['source']
            self.assertEqual(b'override', base64.b64decode(data.split(',', 1)[1]))

    def test_export_closes_archive_if_a_later_part_is_invalid(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            source, target = root / 'model.yml', root / 'model.bbmodel'
            source.write_text(yaml.safe_dump({'parts': {'base': {'material': 'STONE'}, 'broken': {}}}))
            archive = root / 'client.jar'
            with zipfile.ZipFile(archive, 'w') as jar:
                jar.writestr('assets/minecraft/textures/block/stone.png', b'block')
            reader = zipfile.ZipFile(archive)
            with patch('blockbench_model.zipfile.ZipFile', return_value=reader), self.assertRaises(KeyError):
                export_model(source, target, client_jar=archive)
            self.assertIsNone(reader.fp)
            self.assertFalse(target.exists())

    def test_bundled_model_round_trip(self):
        source = Path(__file__).resolve().parents[1] / 'src/main/resources/model.yml'
        original = yaml.safe_load(source.read_text())
        with tempfile.TemporaryDirectory() as folder:
            bb, output = Path(folder) / 'model.bbmodel', Path(folder) / 'model.yml'
            export_model(source, bb)
            import_model(bb, output)
            actual = yaml.safe_load(output.read_text())
            self.assertEqual(original['label'], actual['label'])
            self.assertEqual(len(original['parts']), len(actual['parts']))
            for key, part in original['parts'].items():
                self.assertEqual(part['material'], actual['parts'][key]['material'])
                self.assertEqual(part.get('material-placeholder'), actual['parts'][key].get('material-placeholder'))
                for field in ['translation', 'scale']:
                    for a, b in zip(part[field], actual['parts'][key][field]):
                        self.assertAlmostEqual(a, b)

    def test_rotation_and_item_metadata_round_trip(self):
        with tempfile.TemporaryDirectory() as folder:
            source, bb, output = [Path(folder) / file for file in ['source.yml', 'model.bbmodel', 'out.yml']]
            part = {'type': 'item', 'material': 'AMETHYST_SHARD', 'custom-model-data': 42,
                    'translation': [.2, 1.5, -.4], 'rotation': [25, 40, 75], 'scale': [.4, .8, .3]}
            source.write_text(yaml.safe_dump({'parts': {'crystal': part}}))
            export_model(source, bb); import_model(bb, output)
            actual = yaml.safe_load(output.read_text())['parts']['crystal']
            self.assertEqual(actual['custom-model-data'], 42)
            for a, b in zip(part['translation'], actual['translation']):
                self.assertAlmostEqual(a, b)
            for row_a, row_b in zip(matrix(part['rotation']), matrix(actual['rotation'])):
                for a, b in zip(row_a, row_b): self.assertAlmostEqual(a, b)

    def test_moved_pivot_is_baked_into_translation(self):
        with tempfile.TemporaryDirectory() as folder:
            bb, output = Path(folder) / 'model.bbmodel', Path(folder) / 'out.yml'
            bb.write_text(json.dumps({'elements': [{'name': 'test [block:STONE]', 'from': [16, 0, 0], 'to': [32, 16, 16], 'origin': [0, 0, 0], 'rotation': [0, 0, 90]}]}))
            import_model(bb, output)
            position = yaml.safe_load(output.read_text())['parts']['test']['translation']
            self.assertAlmostEqual(position[0], 0); self.assertAlmostEqual(position[1], 1)

    def run_converter(self, *args):
        script = Path(__file__).resolve().with_name('blockbench_model.py')
        return subprocess.run([sys.executable, '-B', script, *args], text=True, capture_output=True)

    def test_check_reads_bundled_model_without_creating_or_changing_files(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            model = root / 'model.bbmodel'
            original = (Path(__file__).resolve().parents[1] / 'model.bbmodel').read_bytes()
            model.write_bytes(original)
            result = self.run_converter('check', model)
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertIn('8 exported parts', result.stdout)
            self.assertEqual([model], list(root.iterdir()))
            self.assertEqual(original, model.read_bytes())

    def test_check_and_import_reject_the_same_invalid_parts_before_writing(self):
        cube = {'name': 'base [block:STONE]', 'from': [0, 0, 0], 'to': [16, 16, 16]}
        with tempfile.TemporaryDirectory() as folder:
            source, output = Path(folder) / 'model.bbmodel', Path(folder) / 'model.yml'
            output.write_text('label: {scale: 0.3}\n')
            for change, expected in [
                    ({'from': [0, 1]}, 'from'), ({'rotation': [0, False, 0]}, 'rotation'),
                    ({'origin': [0, float('nan'), 0]}, 'origin'), ({'to': [0.00000001, 16, 16]}, 'scale'),
                    ({'to': [5761, 16, 16]}, 'scale'), ({'origin': [3000, 0, 0], 'rotation': [0, 180, 0]}, 'translation'),
                    ({'name': 'base [block:AIR]'}, 'air'), ({'name': 'sign [block:STONE:42]'}, 'item display'),
                    ({'name': 'gem [item:DIAMOND:2147483648]'}, '32-bit')]:
                with self.subTest(change=change):
                    source.write_text(json.dumps({'elements': [{**cube, **change}]}))
                    result = self.run_converter('check', source)
                    self.assertEqual(1, result.returncode)
                    self.assertIn(expected, result.stderr)
                    self.assertNotIn('Traceback', result.stderr)
                    with self.assertRaisesRegex(ValueError, expected):
                        import_model(source, output)
                    self.assertEqual('label: {scale: 0.3}\n', output.read_text())

    def test_check_validates_groups_and_counts_only_exported_cubes(self):
        model = {'elements': [{'export': False}, {'name': 'STONE', 'from': [-5760, 0, 0], 'to': [0, 16, 16]}]}
        with tempfile.TemporaryDirectory() as folder:
            source = Path(folder) / 'model.bbmodel'
            source.write_text(json.dumps(model))
            result = self.run_converter('check', source)
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertIn('1 exported part.', result.stdout)
            model['groups'] = [{'rotation': [0, 45, 0]}]
            source.write_text(json.dumps(model))
            result = self.run_converter('check', source)
            self.assertEqual(1, result.returncode)
            self.assertIn('Rotated groups', result.stderr)

    def test_check_rejects_an_output_path_and_conversions_still_require_one(self):
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder) / 'untouched.yml'
            for args in [('check', 'missing.bbmodel', output), ('check', 'missing.bbmodel', '--client-jar'),
                         ('export', 'missing.yml'), ('import', 'missing.bbmodel')]:
                self.assertEqual(2, self.run_converter(*args).returncode)
            self.assertFalse(output.exists())

    def test_import_preserves_existing_settings_and_rejects_invalid_yaml_roots(self):
        with tempfile.TemporaryDirectory() as folder:
            source, output = Path(folder) / 'model.bbmodel', Path(folder) / 'out.yml'
            source.write_text(json.dumps({'elements': [{'name': 'STONE', 'from': [0, 0, 0], 'to': [1, 1, 1]}]}))
            output.write_text('label: {scale: 0.3}\nrunes: {enabled: false}\n')
            import_model(source, output)
            saved = yaml.safe_load(output.read_text())
            self.assertEqual({'scale': 0.3}, saved['label'])
            self.assertEqual({'enabled': False}, saved['runes'])
            output.write_text('[]')
            with self.assertRaisesRegex(ValueError, 'mapping'):
                import_model(source, output)
            self.assertEqual('[]', output.read_text())

    def test_rotated_groups_reject_without_overwriting_output(self):
        with tempfile.TemporaryDirectory() as folder:
            bb, output = Path(folder) / 'model.bbmodel', Path(folder) / 'out.yml'
            bb.write_text(json.dumps({'elements': [], 'outliner': [{'rotation': [0, 45, 0]}]}))
            output.write_text('original')
            with self.assertRaises(ValueError): import_model(bb, output)
            self.assertEqual(output.read_text(), 'original')


if __name__ == '__main__': unittest.main()
