"""Beta 发布前比较推送两端及历史发布标签，不依赖 Android SDK。"""

import os
import re
import subprocess
import sys


def git(*args: str) -> str:
    return subprocess.check_output(['git', *args], encoding='utf-8')


def version_name(commit: str) -> str:
    if not re.fullmatch(r'[0-9a-f]{40}', commit) or commit == '0' * 40:
        raise ValueError('缺少有效的推送基线或目标提交')
    content = git('show', f'{commit}:app/build.gradle.kts')
    # 兼容旧版本直接给 versionName 赋值；新版声明异常时不得回退到旧格式。
    for field in (r'val\s+appVersionName', 'versionName'):
        values = re.findall(rf'^\s*{field}\s*=\s*(.*)$', content, re.MULTILINE)
        if values:
            match = re.fullmatch(r'"([0-9.]+)"\s*(?://.*)?', values[0])
            if len(values) == 1 and match:
                return match[1]
            break
    raise ValueError(f'无法从 {commit}:app/build.gradle.kts 确定唯一版本号')


def version_code(name: str) -> int:
    # 与 app/build.gradle.kts 的 versionCodeOf 保持相同的十进制映射与 Android 范围。
    if not re.fullmatch(r'[0-9]+\.[0-9]+(?:\.[0-9]+)?', name):
        raise ValueError(f'版本格式必须是 major.minor[.patch]：{name}')
    major, minor, patch = (list(map(int, name.split('.'))) + [0])[:3]
    code = major * 1_000_000 + minor * 1_000 + patch
    if minor >= 1000 or patch >= 1000 or not 1 <= code <= 2_100_000_000:
        raise ValueError(f'版本号超出范围：{name}')
    return code


def detect_change(before: str, after: str) -> dict[str, str]:
    old, new = version_name(before), version_name(after)
    baseline, code = version_code(old), version_code(new)
    if old == new:
        return {'changed': 'false'}

    for tag in git('tag', '--list', 'beta-*').splitlines():
        # 同一提交的重跑可继续发布草稿；不能把别的提交的标签当作此次发布。
        if tag == f'beta-{new}' and git('rev-parse', f'refs/tags/{tag}^{{commit}}').strip() == after:
            continue
        baseline = max(baseline, version_code(tag.removeprefix('beta-')))
    if code <= baseline:
        raise ValueError(f'versionCode 必须严格递增：{new} ({code}) 未超过基线 {baseline}')
    return {'changed': 'true', 'version_name': new, 'version_code': str(code)}


if __name__ == '__main__':
    try:
        outputs = detect_change(os.environ['BEFORE_SHA'], os.environ['GITHUB_SHA'])
    except (ValueError, subprocess.CalledProcessError) as error:
        sys.exit(f'::error::Beta 版本校验失败：{error}')
    with open(os.environ['GITHUB_OUTPUT'], 'a', encoding='utf-8') as output:
        for key, value in outputs.items():
            print(f'{key}={value}', file=output)
