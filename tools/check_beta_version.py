"""Beta 发布前比较推送两端及历史发布标签，不依赖 Android SDK。"""

import os
import re
import subprocess
import sys


def git(*args: str) -> str:
    return subprocess.check_output(['git', *args], encoding='utf-8')


def strip_comments(source: str) -> str:
    """把 Kotlin 行注释与（可嵌套的）块注释替换为空格，保留换行。"""
    result: list[str] = []
    index, length = 0, len(source)
    block_depth = 0
    while index < length:
        char = source[index]
        pair = source[index:index + 2]
        if block_depth:
            if pair == '/*':
                block_depth += 1
                result.append('  ')
                index += 2
            elif pair == '*/':
                block_depth -= 1
                result.append('  ')
                index += 2
            else:
                result.append('\n' if char == '\n' else ' ')
                index += 1
            continue
        if pair == '/*':
            block_depth = 1
            result.append('  ')
            index += 2
        elif pair == '//':
            while index < length and source[index] != '\n':
                result.append(' ')
                index += 1
        elif source.startswith('"""', index):
            # 多行字符串内的示例声明不是代码；保留占位符，避免把动态赋值当作空白。
            end = source.find('"""', index + 3)
            if end < 0:
                raise ValueError('未闭合的 Kotlin 多行字符串')
            result.append('""""""')
            index = end + 3
        elif char in ('"', "'"):
            quote = char
            end = index + 1
            while end < length and source[end] != quote:
                end += 2 if source[end] == '\\' else 1
            end = min(end + 1, length)
            result.append(source[index:end])
            index = end
        else:
            result.append(char)
            index += 1
    return ''.join(result)


def version_from_content(content: str) -> str:
    content = strip_comments(content)
    # 兼容旧版本直接给 versionName 赋值；新版声明异常时不得回退到旧格式。
    for field in (r'val\s+appVersionName', 'versionName'):
        values = re.findall(rf'^\s*{field}\s*=\s*(.*)$', content, re.MULTILINE)
        if values:
            match = re.fullmatch(r'"([0-9.]+)"\s*(?://.*)?', values[0])
            if len(values) == 1 and match:
                return match[1]
            break
    raise ValueError('无法从 app/build.gradle.kts 确定唯一版本号')


def version_name(commit: str) -> str:
    if not re.fullmatch(r'[0-9a-f]{40}', commit) or commit == '0' * 40:
        raise ValueError('缺少有效的推送基线或目标提交')
    content = git('show', f'{commit}:app/build.gradle.kts')
    try:
        return version_from_content(content)
    except ValueError as error:
        raise ValueError(f'无法从 {commit}:app/build.gradle.kts 确定唯一版本号') from error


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


def require_env(name: str) -> str:
    value = os.environ.get(name)
    if not value:
        raise ValueError(f'缺少环境变量：{name}')
    return value


def current_version(path: str) -> str:
    with open(path, encoding='utf-8') as build_file:
        name = version_from_content(build_file.read())
    return f'{name} {version_code(name)}'


def main(argv: list[str] | None = None) -> None:
    args = sys.argv[1:] if argv is None else argv
    try:
        if len(args) == 2 and args[0] == '--print-version':
            print(current_version(args[1]))
            return
        if args:
            raise ValueError(f'未知参数：{" ".join(args)}')
        before = require_env('BEFORE_SHA')
        after = require_env('GITHUB_SHA')
        output_path = require_env('GITHUB_OUTPUT')
        outputs = detect_change(before, after)
        with open(output_path, 'a', encoding='utf-8') as output:
            for key, value in outputs.items():
                print(f'{key}={value}', file=output)
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        sys.exit(f'::error::Beta 版本校验失败：{error}')


if __name__ == '__main__':
    main()
