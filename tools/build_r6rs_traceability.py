#!/usr/bin/env python3
"""冻结官方原文并索引全部声明及叙述章节；索引存在不代表符合性已通过。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
from urllib.parse import urljoin

from build_r6rs_reference import Declarations, verify_sources

ROOT = Path(__file__).resolve().parents[1]


def normalized(text):
    return re.sub(r'\s+', ' ', text.replace('\u200c', ' ')).strip()


class Sections(Declarations):
    def __init__(self):
        super().__init__()
        self.section = 'preamble'
        self.sections = {'preamble': {'heading': '', 'parts': [], 'images': []}}
        self.declaration_section = self.section
        self.locations = []
        self.heading_tag = None
        self.heading_parts = []

    def sync(self):
        while len(self.locations) < len(self.entries):
            self.locations.append(self.declaration_section)

    def handle_starttag(self, tag, attrs):
        fields = dict(attrs)
        anchor = fields.get('name', fields.get('id', ''))
        if tag == 'a' and anchor.startswith('node_sec_'):
            if anchor in self.sections:
                raise ValueError('重复章节锚点: ' + anchor)
            self.section = anchor
            self.sections[anchor] = {'heading': '', 'parts': [], 'images': []}
        if re.fullmatch(r'h[1-6]', tag):
            self.heading_tag, self.heading_parts = tag, []
        if tag == 'img':
            self.sections[self.section]['images'].append(fields.get('src', ''))
        capture = self.capture
        super().handle_starttag(tag, attrs)
        if capture is None and self.capture is not None:
            self.declaration_section = self.section
        self.sync()

    def handle_endtag(self, tag):
        if tag == self.heading_tag:
            self.sections[self.section]['heading'] = normalized(''.join(self.heading_parts))
            self.heading_tag = None
        super().handle_endtag(tag)
        self.sync()

    def handle_data(self, data):
        self.sections[self.section]['parts'].append(data)
        if self.heading_tag is not None:
            self.heading_parts.append(data)
        super().handle_data(data)
        self.sync()


def filename(url):
    match = re.fullmatch(r'https://www\.r6rs\.org/final/html/(r6rs(?:-lib)?)/(r6rs(?:-lib)?-Z-H-[0-9]+\.html)', url)
    if not match or not match[2].startswith(match[1] + '-Z-H-'):
        raise ValueError('需要固定的R6RS官方HTML地址: ' + url)
    return match[2]


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def identifier(kind, url, text=''):
    return kind + '-' + digest((url + '\n' + text).encode('utf-8'))[:20]


def build(reference, html):
    if not isinstance(reference, list) or not reference:
        raise ValueError('声明索引必须为非空列表')
    sections, declarations, pages, seen = [], [], [], set()
    for page in reference:
        name = filename(page['url'])
        if name in seen:
            raise ValueError('重复原文页: ' + name)
        seen.add(name)
        raw = (html / name).read_bytes()
        if digest(raw) != page['sha256']:
            raise ValueError('原文SHA-256与冻结声明索引不一致: ' + name)
        parser = Sections()
        parser.feed(raw.decode('utf-8'))
        parser.close()
        if not parser.document or parser.pending is not None:
            raise ValueError('官方HTML或跨行声明不完整: ' + name)
        unique = {}
        for signature, anchor in zip(parser.entries, parser.locations):
            unique.setdefault(signature, anchor)
        # Entry-format examples are intentionally not public declarations in the frozen index.
        if name == 'r6rs-Z-H-9.html':
            unique = {}
        if list(unique) != page['declarations']:
            raise ValueError('声明形状或顺序与冻结索引不一致: ' + name)
        section_ids = {}
        for anchor, value in parser.sections.items():
            url = page['url'] + ('' if anchor == 'preamble' else '#' + anchor)
            section_id = identifier('section', url)
            section_ids[anchor] = section_id
            text = normalized(''.join(value['parts']))
            sections.append({'id': section_id, 'url': url, 'page_sha256': page['sha256'],
                'heading': value['heading'], 'text': text, 'text_sha256': digest(text.encode('utf-8')),
                'images': value['images'], 'review_status': '待逐条审计',
                'note': '完整章节入口；其中规范义务、示例、说明和未指定行为仍须人工分解，未自动裁定。'})
        for signature, anchor in unique.items():
            declarations.append({'id': identifier('declaration', page['url'], signature),
                'signature': signature, 'section': section_ids[anchor], 'page': page['url'],
                'page_sha256': page['sha256'], 'review_status': '待逐条审计'})
        pages.append({'url': page['url'], 'sha256': page['sha256'], 'file': name,
                      'declarations': len(unique), 'sections': len(parser.sections)})
    sources = {page['url'] for page in pages}
    for section in sections:
        sources.update(urljoin(section['url'], image) for image in section['images'])
    verify_sources(html, sources)
    ids = [row['id'] for row in sections + declarations]
    if len(set(ids)) != len(ids):
        raise ValueError('追踪标识符碰撞')
    return {'schema_version': 1, 'standard': 'R6RS', 'complete_conformance': False,
        'note': '全文章节与全部声明可追踪，不等于所有语义条款已完成测试；不得按索引条数计算实现完成率。',
        'totals': {'pages': len(pages), 'sections': len(sections), 'declarations': len(declarations),
                   'reviewed_declarations': 0, 'reviewed_sections': 0},
        'pages': pages, 'sections': sections, 'declarations': declarations}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--reference', type=Path, default=ROOT / 'docs/reference/r6rs-declarations.json')
    parser.add_argument('--html', type=Path, default=ROOT / 'testkit/standard/official')
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    reference = json.loads(args.reference.read_text(encoding='utf-8'))
    report = build(reference, args.html)
    report['reference_index_sha256'] = digest(args.reference.read_bytes())
    expected = json.dumps(report, ensure_ascii=False, indent=2) + '\n'
    if args.check:
        if args.output.read_text(encoding='utf-8') != expected:
            raise ValueError('追踪索引与冻结原文不同步；不会自动覆盖人工审计')
    else:
        with args.output.open('x', encoding='utf-8') as stream:
            stream.write(expected)
    print(json.dumps(report['totals'], ensure_ascii=False))


if __name__ == '__main__':
    main()
