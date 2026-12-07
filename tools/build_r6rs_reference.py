#!/usr/bin/env python3
"""从 R6RS 官方 HTML 报告提取声明，生成可核对的中文索引。"""
import argparse
import hashlib
import json
import re
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import urljoin


class Declarations(HTMLParser):
    def __init__(self):
        super().__init__()
        self.depth = 0
        self.capture = None
        self.parts = []
        self.entries = []
        self.title = []
        self.heading = False
        self.pending = None
        self.document = False

        self.image_names = set()

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if tag == 'img':
            self.image_names.add(attrs['src'])
        if tag == 'html':
            self.document = True
        if tag == 'h1':
            self.heading = True
        if tag == 'div':
            self.depth += 1
            if self.capture is None and attrs.get('align') == 'left':
                self.capture = self.depth
                self.parts = []

    def handle_endtag(self, tag):
        if tag == 'h1':
            self.heading = False
        if tag == 'div':
            if self.capture == self.depth:
                text = re.sub(r'\s+', ' ', ''.join(self.parts).replace('\u200c', ' ')).strip()
                match = re.search(r'\s+(procedure|(?:auxiliary )?syntax|record type|condition type|thread parameter)(?:\s*\(expand\))?\s*$', text)
                if match:
                    signature = text[:match.start()].strip()
                    category = text[match.start():].strip()
                    if signature.count('(') > signature.count(')'):
                        self.pending = [signature + ' ', category]
                    else:
                        self.entries.append(signature + ' ' + category)
                elif text == '(bytevector-fill! bytevector fill)':
                    # The final report omits the procedure label on this declaration.
                    self.entries.append(text + ' procedure')
                self.capture = None
            self.depth -= 1

    def handle_data(self, data):
        if self.pending is not None and self.capture is None:
            for ch in data:
                self.pending[0] += ch
                if self.pending[0].count('(') == self.pending[0].count(')'):
                    self.entries.append(re.sub(r'\s+', ' ', self.pending[0]).strip() + ' ' + self.pending[1])
                    self.pending = None
                    break
        if self.capture is not None:
            self.parts.append(data)
        if self.heading:
            self.title.append(data)


def parse_page(url, raw, sources):
    parser = Declarations()
    parser.feed(raw.decode('utf-8'))
    parser.close()
    if not parser.document:
        raise ValueError(f'官方响应不是 HTML 文档: {url}')
    if parser.pending is not None:
        raise ValueError(f'官方声明续行未完整解析: {url}')
    if any(s.count('(') != s.count(')') for s in parser.entries):
        raise ValueError(f'官方声明括号不完整: {url}')
    sources.update(urljoin(url, name) for name in parser.image_names)
    return {'url': url, 'sha256': hashlib.sha256(raw).hexdigest(),
            'chapter': re.sub(r'\s+', ' ', ''.join(parser.title)).strip(),
            'declarations': [] if url.endswith('/r6rs-Z-H-9.html') else list(dict.fromkeys(parser.entries))}


def verify_sources(html, urls):
    urls = set(urls) | {
        'https://www.r6rs.org/final/html/r6rs/r6rs-Z-H-1.html',
        'https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib.html',
    }
    manifest = json.loads((html / 'sources.json').read_text(encoding='utf-8'))
    if len(urls) != len(manifest) or {row['url'] for row in manifest.values()} != urls:
        raise ValueError('来源清单与正文、插图和授权页不一致')
    for name, record in manifest.items():
        if name != record['url'].rsplit('/', 1)[1] or Path(name).name != name:
            raise ValueError('原文文件名不符: ' + name)
        if hashlib.sha256((html / name).read_bytes()).hexdigest() != record['sha256']:
            raise ValueError('原文 SHA-256 不符: ' + name)


def read_pages(html, reference):
    urls = [f'https://www.r6rs.org/final/html/{family}/{family}-Z-H-{number}.html'
            for family, numbers in [('r6rs', range(3, 22)), ('r6rs-lib', range(2, 21))]
            for number in numbers]
    pins = json.loads(reference.read_text(encoding='utf-8'))
    if [page['url'] for page in pins] != urls:
        raise ValueError('冻结清单的 38 个官方页面或顺序不符')
    results = []
    sources = set(urls)
    for page in pins:
        url = page['url']
        raw = (html / url.rsplit('/', 1)[1]).read_bytes()
        if hashlib.sha256(raw).hexdigest() != page['sha256']:
            raise ValueError(f'原文 SHA-256 不符: {url}')
        results.append(parse_page(url, raw, sources))
    verify_sources(html, sources)
    return results


def main():
    root = Path(__file__).resolve().parents[1]
    default_output = root / 'docs' / 'reference'
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--html', type=Path, default=root / 'testkit/standard/official', help='冻结的官方 HTML 目录')
    parser.add_argument('--reference', type=Path, help='离线核对的原文摘要清单，默认使用项目冻结清单')
    parser.add_argument('--output', type=Path, default=default_output, help='两份生成索引的目录')
    args = parser.parse_args()
    results = read_pages(args.html, args.reference or default_output / 'r6rs-declarations.json')
    output = args.output
    output.mkdir(parents=True, exist_ok=True)
    (output / 'r6rs-declarations.json').write_text(
        json.dumps(results, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    lines = ['# R6RS 官方语法与过程声明索引', '',
             '本索引从 R6RS 官方最终报告提取。机器可读条目见[r6rs-declarations.json](r6rs-declarations.json)。', '',
             '本索引保留官方参数名和调用形状，供完整性核对；中文语义、导入库和示例见',
             '[R6RS 语言手册](../R6RS-LANGUAGE-REFERENCE.md)。声明末尾的 procedure 表示过程，',
             'syntax 表示语法。相同过程的不同参数形式分别列出。索引不是当前 VM 的实现声明。', '',
             '来源 URL 和逐页 SHA-256 保存在同目录的 `r6rs-declarations.json`。', '',
             '正文中的辅助关键字、记录子句和由模式批量定义的名称还需结合手册阅读；',
             '本提取器不把叙述中的所有标识符误判为公开导出。', '']
    count = 0
    for item in results:
        entries = item['declarations']
        if not entries:
            continue
        count += len(entries)
        lines += [f"## {'主报告' if '/r6rs/' in item['url'] else '标准库报告'}：{item['url'].rsplit('/', 1)[-1]}", '',
                  f"[官方原文]({item['url']})", '', '```scheme', *entries, '```', '']
    lines += [f'共提取 {count} 条声明形式；这不是独立导出名称数量，也不是符合性测试数量。', '']
    (output / 'R6RS-DECLARATIONS.md').write_text('\n'.join(lines), encoding='utf-8')
    print(f'已生成 {count} 条声明形式，来源 {len(results)} 页。')


if __name__ == '__main__':
    main()
