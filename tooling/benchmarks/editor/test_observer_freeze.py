import importlib.util
from pathlib import Path
import tempfile
import unittest
spec = importlib.util.spec_from_file_location('freeze', Path(__file__).with_name('observer-freeze.py'))
freeze = importlib.util.module_from_spec(spec)
spec.loader.exec_module(freeze)


class FreezeTest(unittest.TestCase):
    def test_complete_inventory_rejects_added_removed_and_changed_inputs(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            java, index = root / 'java', root / 'index'
            java.write_text('java')
            index.write_text('index')
            source, classes, corpus = (root / n for n in ('source', 'classes', 'corpus'))
            for path in (source, classes, corpus):
                path.mkdir()
                (path / 'original').write_text('v1')
            java_link = root / 'java-link'
            java_link.symlink_to(java)
            command = [str(java_link), '-cp', str(classes), 'p.studio.app.StudioEditorBenchmark']
            files = freeze.inventory(command, [str(source)], str(corpus), str(index))
            manifest = dict(command=command, sourceRoots=[str(source)], corpusDirectory=str(corpus),
                            corpusIndex=str(index), candidateFiles=files, frozenFiles=files)
            self.assertEqual(freeze.verify(manifest), freeze.identity(manifest))
            for path in (source, classes, corpus):
                extra = path / 'new'
                extra.write_text('unexpected')
                with self.assertRaisesRegex(ValueError, 'drift'):
                    freeze.verify(manifest)
                extra.unlink()
            (classes / 'original').unlink()
            with self.assertRaisesRegex(ValueError, 'drift'):
                freeze.verify(manifest)
            (classes / 'original').write_text('v2')
            with self.assertRaisesRegex(ValueError, 'drift'):
                freeze.verify(manifest)

    def test_source_links_fingerprint_target_without_reading_external_content(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            source = root / 'source'
            source.mkdir()
            external = root / 'external'
            external.write_text('external one')
            link = source / 'link'
            link.symlink_to(external)
            before = freeze.tree(source, source=True)
            external.write_text('external two')
            self.assertEqual(freeze.tree(source, source=True), before)
            link.unlink()
            link.symlink_to(root / 'different')
            self.assertNotEqual(freeze.tree(source, source=True), before)


if __name__ == '__main__':
    unittest.main()
