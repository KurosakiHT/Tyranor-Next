import io
import os
import subprocess
import tempfile
import unittest
from contextlib import redirect_stdout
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
        for invalid in (
            '',
            'val appVersionName = dynamic\nversionName = "1.0"',
            valid + '\n' + valid,
            '/*\n' + valid + '\n*/',
        ):
            with self.assertRaises(ValueError):
                self.detect(invalid, valid)
            with self.assertRaises(ValueError):
                self.detect(valid, invalid)

    def test_ignores_version_declarations_in_kotlin_comments(self):
        valid = 'val appVersionName = "1.88"'
        commented = '/*\nval appVersionName = "9.99"\n/* nested */\nversionName = "9.98"\n*/\n' + valid
        self.assertEqual(self.detect(valid, commented), {'changed': 'false'})
        self.assertEqual(self.detect(commented, valid), {'changed': 'false'})
        inline = 'val marker = "/*"\nval appVersionName = /* 注释 */ "1.88" // 行注释\n'
        self.assertEqual(self.detect(valid, inline), {'changed': 'false'})

    def test_ignores_example_in_raw_string(self):
        example = 'val example = """\nval appVersionName = "9.99"\n"""\n'
        self.assertEqual(beta.version_from_content(example + 'val appVersionName = "1.88"'), '1.88')
        with self.assertRaises(ValueError):
            beta.version_from_content(example)

    def test_prints_current_version_in_gradle_output_format(self):
        with tempfile.TemporaryDirectory() as directory:
            path = os.path.join(directory, 'build.gradle.kts')
            with open(path, 'w', encoding='utf-8') as build_file:
                build_file.write('val appVersionName = "1.88"\n')
            self.assertEqual(beta.current_version(path), '1.88 1088000')
            stdout = io.StringIO()
            with redirect_stdout(stdout):
                beta.main(['--print-version', path])
            self.assertEqual(stdout.getvalue(), '1.88 1088000\n')

    def test_missing_environment_variables_fail_uniformly(self):
        variables = {'BEFORE_SHA': self.before, 'GITHUB_SHA': self.after, 'GITHUB_OUTPUT': os.devnull}
        for missing in variables:
            for value in (None, ''):
                with self.subTest(missing=missing, value=value):
                    env = {key: item for key, item in variables.items() if key != missing}
                    if value is not None:
                        env[missing] = value
                    with patch.dict(os.environ, env, clear=True), \
                            patch.object(beta, 'detect_change', return_value={'changed': 'false'}):
                        with self.assertRaises(SystemExit) as raised:
                            beta.main([])
                    message = str(raised.exception.code)
                    self.assertTrue(message.startswith('::error::Beta 版本校验失败：'), message)
                    self.assertIn(f'缺少环境变量：{missing}', message)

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
