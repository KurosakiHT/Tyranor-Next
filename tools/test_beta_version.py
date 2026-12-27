import subprocess
import unittest
from unittest.mock import patch

if __package__:
    from . import check_beta_version as beta
else:
    import check_beta_version as beta


class BetaVersionTest(unittest.TestCase):
    before = 'a' * 40
    after = 'b' * 40

    def detect(self, old, new, tags=(), tag_commit=None):
        def git(*args):
            if args == ('show', f'{self.before}:app/build.gradle.kts'):
                return old
            if args == ('show', f'{self.after}:app/build.gradle.kts'):
                return new
            if args == ('tag', '--list', 'beta-*'):
                return '\n'.join(tags)
            if args == ('rev-parse', 'refs/tags/beta-1.89^{commit}'):
                return tag_commit
            self.fail(f'unexpected git call: {args}')

        with patch.object(beta, 'git', git):
            return beta.detect_change(self.before, self.after)

    def test_uses_push_baseline_and_decimal_components(self):
        self.assertEqual(
            self.detect('versionName = "1.8"', 'val appVersionName = "1.09.008"'),
            {'changed': 'true', 'version_name': '1.09.008', 'version_code': '1009008'},
        )

    def test_unchanged_skips_release(self):
        name = 'val appVersionName = "1.88"'
        self.assertEqual(self.detect(name, name), {'changed': 'false'})

    def test_unreadable_baseline_stops_release(self):
        for before in ('', '0' * 40):
            with self.assertRaises(ValueError):
                beta.detect_change(before, self.after)
        with patch.object(beta, 'git', side_effect=subprocess.CalledProcessError(128, 'git show')):
            with self.assertRaises(subprocess.CalledProcessError):
                beta.detect_change(self.before, self.after)

    def test_missing_or_ambiguous_version_stops_release(self):
        valid = 'val appVersionName = "1.88"'
        for invalid in ('', 'val appVersionName = dynamic\nversionName = "1.0"', valid + '\n' + valid):
            with self.assertRaises(ValueError):
                self.detect(invalid, valid)
            with self.assertRaises(ValueError):
                self.detect(valid, invalid)

    def test_rejects_invalid_or_non_increasing_code(self):
        for name in ('1', '1.89.0.1', '1.89-dev', '1.1000', '1.89.1000', '2100.0.1', '4296.0', '0.0', '1.87', '1.88.0'):
            with self.subTest(name=name), self.assertRaises(ValueError):
                self.detect('val appVersionName = "1.88"', f'val appVersionName = "{name}"')

    def test_highest_beta_tag_is_an_independent_floor(self):
        old, new = 'val appVersionName = "1.88"', 'val appVersionName = "1.89"'
        for tags in (['beta-1.100', 'beta-1.9'], ['beta-1.89.0'], ['beta-invalid'], ['beta-1.89']):
            with self.subTest(tags=tags), self.assertRaises(ValueError):
                self.detect(old, new, tags, self.before)
        self.assertEqual(self.detect(old, new, ['beta-1.89'], self.after)['changed'], 'true')
        with self.assertRaises(ValueError):
            self.detect(old, new, ['beta-1.89', 'beta-1.90'], self.after)


if __name__ == '__main__':
    unittest.main()
