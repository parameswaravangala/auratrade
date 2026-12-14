import tempfile
import unittest
import zipfile
from datetime import date
from pathlib import Path
from check_archives import HEADER, archive_name, inventory

D = date(2014, 1, 2)


class InventoryTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)

    def make(self, folder=None, trade_date='02-JAN-2014', price='10'):
        folder = folder or self.root
        folder.mkdir(exist_ok=True)
        p = folder / archive_name(D)
        row = ['ABC', 'EQ', price, '11', '9', '10', '10', '9', '100', '1000', trade_date, '2', 'INE000A01010', '']
        with zipfile.ZipFile(p, 'w') as z:
            z.writestr(archive_name(D)[:-4], ','.join(HEADER + ['']) + '\n' + ','.join(row) + '\n')
        return p

    def result(self):
        return inventory([D], [self.root])['daily'][0]

    def test_missing(self):
        self.assertEqual(self.result()['status'], 'MISSING_IN_SCANNED_ROOTS')

    def test_structure(self):
        self.make()
        r = self.result()
        self.assertEqual((r['status'], r['rows'], r['known_pin_checked']), ('STRUCTURE_OK', 1, False))

    def test_wrong_date(self):
        self.make(trade_date='03-JAN-2014')
        self.assertEqual(self.result()['status'], 'INVALID')

    def test_corrupt(self):
        (self.root / archive_name(D)).write_bytes(b'not zip')
        self.assertEqual(self.result()['status'], 'INVALID')

    def test_conflict(self):
        self.make()
        self.make(self.root / 'other', price='12')
        self.assertEqual(self.result()['status'], 'REVIEW')

    def test_duplicate_bytes(self):
        p = self.make()
        folder = self.root / 'other'
        folder.mkdir()
        (folder / p.name).write_bytes(p.read_bytes())
        r = self.result()
        self.assertEqual((r['status'], r['files']), ('STRUCTURE_OK', 2))

    def test_mixed_bad_good(self):
        self.make()
        self.make(self.root / 'other', trade_date='03-JAN-2014')
        self.assertEqual(self.result()['status'], 'REVIEW')

    def test_missing_root_fails(self):
        with self.assertRaises(ValueError):
            inventory([D], [self.root / 'absent'])

    def test_unplanned_file_ignored(self):
        (self.root / archive_name(date(2024, 1, 2))).write_bytes(b'not zip')
        self.assertEqual(self.result()['status'], 'MISSING_IN_SCANNED_ROOTS')


if __name__ == '__main__':
    unittest.main()
