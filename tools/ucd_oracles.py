"""从 Unicode Character Database 生成期望值，供独立 JVM 的四个测试程序读取。"""
from array import array
from pathlib import Path
import struct

UCD_SHA256 = 'cb1c663d053926500cd501229736045752713a066bd75802098598b7a7056177'
UCD_URL = 'https://www.unicode.org/Public/15.1.0/ucd/UCD.zip'
LIMIT = 0x110000
SCALARS = LIMIT - 0x800
CATEGORIES = 'Cn Lu Ll Lt Lm Lo Mn Mc Me Nd Nl No Pc Pd Ps Pe Pi Pf Po Sm Sc Sk So Zs Zl Zp Cc Cf Cs Co'.split()
SCALAR_FILES = ('ReadMe.txt', 'UnicodeData.txt', 'DerivedCoreProperties.txt', 'PropList.txt',
         'CaseFolding.txt', 'extracted/DerivedNumericValues.txt')

def interval(text):
    endpoints = text.strip().split('..')
    if not 1 <= len(endpoints) <= 2:
        raise ValueError('非法UCD范围')
    low, high = int(endpoints[0], 16), int(endpoints[-1], 16)
    if not 0 <= low <= high < LIMIT:
        raise ValueError('UCD范围越界')
    return low, high

def rows(text):
    for line in text.splitlines():
        data = line.partition('#')[0].strip()
        if data:
            yield [field.strip() for field in data.split(';')]

def unicode_data(text):
    categories = bytearray(LIMIT)
    upper, lower, title = (array('I', range(LIMIT)) for _ in range(3))
    pending = None
    last = -1
    for fields in rows(text):
        if len(fields) != 15:
            raise ValueError('UnicodeData字段数错误')
        cp = int(fields[0], 16)
        if not last < cp < LIMIT:
            raise ValueError('UnicodeData顺序或标量范围错误')
        last = cp
        category = CATEGORIES.index(fields[2])
        if fields[1].endswith(', First>'):
            if pending is not None:
                raise ValueError('UnicodeData嵌套范围')
            pending = (cp, fields[1][:-8], category)
            continue
        if fields[1].endswith(', Last>'):
            if pending is None or fields[1][:-7] != pending[1] or category != pending[2]:
                raise ValueError('UnicodeData范围不匹配')
            low = pending[0]
            categories[low:cp+1] = bytes([category]) * (cp-low+1)
            pending = None
        else:
            if pending is not None:
                raise ValueError('UnicodeData范围缺少结尾')
            categories[cp] = category
        for mapping, field in ((upper, 12), (lower, 13), (title, 14)):
            if fields[field]:
                mapped = int(fields[field], 16)
                if not 0 <= mapped < LIMIT or 0xd800 <= mapped <= 0xdfff:
                    raise ValueError('UnicodeData映射不是标量')
                mapping[cp] = mapped
    if pending is not None:
        raise ValueError('UnicodeData未完成范围')
    return categories, upper, lower, title

def properties(text, names):
    result = {name: bytearray(LIMIT) for name in names}
    for fields in rows(text):
        if len(fields) < 2:
            raise ValueError('Unicode属性字段不足')
        if fields[1] in result:
            low, high = interval(fields[0])
            result[fields[1]][low:high+1] = b'\1' * (high-low+1)
    if any(not any(values) for values in result.values()):
        raise ValueError('缺少所需Unicode属性')
    return result

def scalar_oracle(files, destination):
    categories, upper, lower, title = unicode_data(files['UnicodeData.txt'])
    properties_by_name = properties(files['DerivedCoreProperties.txt'], ('Alphabetic', 'Uppercase', 'Lowercase'))
    whitespace = properties(files['PropList.txt'], ('White_Space',))['White_Space']
    numeric = bytearray(LIMIT)
    for fields in rows(files['extracted/DerivedNumericValues.txt']):
        if len(fields) != 4 or fields[1] == 'NaN':
            raise ValueError('数值属性字段错误')
        low, high = interval(fields[0])
        numeric[low:high+1] = b'\1' * (high-low+1)
    fold = array('I', range(LIMIT))
    for fields in rows(files['CaseFolding.txt']):
        if len(fields) != 4:
            raise ValueError('CaseFolding字段数错误')
        if fields[1] in ('C', 'S'):
            cp, mapped = int(fields[0], 16), fields[2].split()
            if len(mapped) != 1 or not 0 <= cp < LIMIT:
                raise ValueError('简单折叠映射错误')
            fold[cp] = int(mapped[0], 16)
    initial_categories = set('Lu Ll Lt Lm Lo Mn Nl No Pd Pc Po Sc Sm Sk So Co'.split())
    with destination.open('xb') as output:
        output.write(struct.pack('>II', 0x50535531, SCALARS))
        for cp in range(LIMIT):
            if 0xd800 <= cp <= 0xdfff:
                continue
            category = CATEGORIES[categories[cp]]
            initial = (chr(cp) in 'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ!$%&*/:<=>?^_~'
                       if cp < 128 else category in initial_categories)
            subsequent = initial or category in ('Nd', 'Mc', 'Me') or chr(cp) in '+-.@'
            flags = int(initial) | int(subsequent) << 1 | whitespace[cp] << 2 | whitespace[cp] << 3
            flags |= properties_by_name['Alphabetic'][cp] << 4 | numeric[cp] << 5
            flags |= properties_by_name['Uppercase'][cp] << 6 | properties_by_name['Lowercase'][cp] << 7
            flags |= int(category == 'Lt') << 8
            output.write(struct.pack('>BHIIII', categories[cp], flags, upper[cp], lower[cp], title[cp], fold[cp]))


def parse_rows(text):
    if not text.startswith('# NormalizationTest-15.1.0.txt\n'):
        raise ValueError('正规化测试版本不同')
    vectors, part, part_one = [], None, set()
    for number, line in enumerate(text.splitlines(), start=1):
        data = line.partition('#')[0].strip()
        if not data:
            continue
        if data in ('@Part0', '@Part1', '@Part2', '@Part3'):
            part = data
            continue
        fields = data.split(';')
        if part is None or len(fields) != 6 or fields[-1].strip():
            raise ValueError('正规化测试行错误')
        columns = []
        for field in fields[:5]:
            values = tuple(int(cp, 16) for cp in field.split())
            if not values or any(not 0 <= cp <= 0x10ffff or 0xd800 <= cp <= 0xdfff for cp in values):
                raise ValueError('正规化测试列必须为非空标量序列')
            columns.append(values)
        if part == '@Part1':
            if len(columns[0]) != 1 or columns[0][0] in part_one:
                raise ValueError('Part1必须为不重复的单标量源')
            part_one.add(columns[0][0])
        vectors.append((number, ["".join(map(chr, column)) for column in columns]))
    if not vectors or not part_one:
        raise ValueError('缺少正规化测试或Part1')
    return vectors, part_one

def outside_part_one(oracle, part_one):
    raw = Path(oracle).read_bytes()
    if len(raw) != 8 + 1_112_064 * 19 or raw[:8] != b'PSU1' + (1_112_064).to_bytes(4, 'big'):
        raise ValueError('标量预期格式错误')
    index, count = 8, 0
    for cp in range(0x110000):
        if 0xd800 <= cp <= 0xdfff:
            continue
        category = raw[index]
        if category >= 30:
            raise ValueError('未知标量类别')
        if category != 0 and cp not in part_one:
            count += 1
        index += 19
    return count


def decode(field):
    values = [int(value, 16) for value in field.split()]
    if any(not 0 <= cp < 0x110000 or 0xd800 <= cp <= 0xdfff for cp in values):
        raise ValueError('大小写映射包含非法标量')
    return ''.join(chr(cp) for cp in values)

def mappings(files):
    _, upper, lower, title = unicode_data(files['UnicodeData.txt'])
    changed = {cp for cp in range(0x110000) if upper[cp] != cp or lower[cp] != cp or title[cp] != cp}
    special, folds = {}, {}
    for fields in rows(files['SpecialCasing.txt']):
        if len(fields) not in (5, 6) or fields[-1]:
            raise ValueError('SpecialCasing字段格式错误')
        cp = int(fields[0], 16)
        if not 0 <= cp < 0x110000 or 0xd800 <= cp <= 0xdfff:
            raise ValueError('SpecialCasing源不是标量')
        targets = (decode(fields[3]), decode(fields[1]), decode(fields[2]))
        condition = fields[4] if len(fields) == 6 else ''
        if not condition:
            if cp in special:
                raise ValueError('重复无条件大小写映射')
            special[cp] = targets
            changed.add(cp)
        elif condition == 'Final_Sigma':
            if cp != 0x3a3 or targets != ('\u03a3', '\u03c2', '\u03a3'):
                raise ValueError('未知默认上下文大小写规则')
        elif condition.split()[0] not in ('tr', 'az', 'lt'):
            raise ValueError('未裁定的SpecialCasing条件')
    for fields in rows(files['CaseFolding.txt']):
        if len(fields) != 4 or fields[-1]:
            raise ValueError('CaseFolding字段格式错误')
        if fields[1] in ('C', 'F'):
            cp = int(fields[0], 16)
            if not 0 <= cp < 0x110000 or 0xd800 <= cp <= 0xdfff or cp in folds:
                raise ValueError('重复或非法完整折叠源')
            folds[cp] = decode(fields[2])
            changed.add(cp)
    result = {}
    for cp in sorted(changed):
        defaults = special.get(cp, (chr(upper[cp]), chr(lower[cp]), chr(title[cp])))
        result[cp] = (*defaults, folds.get(cp, chr(cp)))
    context_properties = properties(files['DerivedCoreProperties.txt'], ('Cased', 'Case_Ignorable'))
    return result, context_properties

def final_sigma(source, index, context_properties):
    cased, ignored = context_properties['Cased'], context_properties['Case_Ignorable']
    before = index - 1
    while before >= 0 and ignored[ord(source[before])]:
        before -= 1
    after = index + 1
    while after < len(source) and ignored[ord(source[after])]:
        after += 1
    return before >= 0 and cased[ord(source[before])] and (after == len(source) or not cased[ord(source[after])])

def context_result(source, operation, table, context_properties):
    if operation not in (0, 1, 3):
        raise ValueError('多字符titlecase须独立词边界验收')
    result = []
    for i, char in enumerate(source):
        if operation == 1 and char == '\u03a3' and final_sigma(source, i, context_properties):
            result.append('\u03c2')
        else:
            result.append(table.get(ord(char), (char,) * 4)[operation])
    return ''.join(result)

def context_cases(table, context_properties):
    sides = ('', 'A', '\u0391', '1', '-', ' ', '.', "'", '\u0301', 'A\u0301',
             'A\u0345', '\u0345', '\u200d', 'A\u200d', 'A.', '\U00010400', '\u03a3')
    inputs = {before + '\u03a3' + after for before in sides for after in sides}
    inputs.update(('Stra\u00dfe', 'I\u0130\u0131i', 'I\u0307', 'I\u0301', 'J\u0301',
                   '\u012e\u0301', '\u00cc\u00cd\u0128', '\u0307', '\ufb03\u1f80', ''))
    return [(operation, source, context_result(source, operation, table, context_properties))
            for source in sorted(inputs) for operation in (0, 1, 3)]

def encode_text(output, text):
    raw = text.encode('utf-8')
    output.write(struct.pack('>I', len(raw)))
    output.write(raw)

def casing_oracle(files, path):
    table, context_properties = mappings(files)
    contexts = context_cases(table, context_properties)
    with Path(path).open('xb') as output:
        output.write(struct.pack('>III', 0x50534331, 1_112_064, len(table)))
        for cp, targets in table.items():
            output.write(struct.pack('>I', cp))
            for target in targets:
                encode_text(output, target)
        output.write(struct.pack('>I', len(contexts)))
        for operation, source, expected in contexts:
            output.write(struct.pack('>B', operation))
            encode_text(output, source)
            encode_text(output, expected)
    return len(table), len(contexts)


WORD_TEST = 'auxiliary/WordBreakTest.txt'
BREAK, JOIN = '\u00f7', '\u00d7'

def parse_words(text):
    if not text.startswith('# WordBreakTest-15.1.0.txt\n'):
        raise ValueError('词边界资产版本不同')
    result = []
    for line_number, line in enumerate(text.splitlines(), 1):
        data = line.partition('#')[0].split()
        if not data:
            continue
        if len(data) < 3 or len(data) % 2 == 0 or data[0] != BREAK or data[-1] != BREAK:
            raise ValueError('词边界行格式错误')
        scalars, boundaries = [], []
        for i, token in enumerate(data):
            if i % 2 == 0:
                if token not in (BREAK, JOIN):
                    raise ValueError('未知词边界标记')
                if token == BREAK:
                    boundaries.append(len(scalars))
            else:
                cp = int(token, 16)
                if not 0 <= cp <= 0x10ffff or 0xd800 <= cp <= 0xdfff:
                    raise ValueError('词边界资产包含非法标量')
                scalars.append(cp)
        result.append((line_number, ''.join(chr(cp) for cp in scalars), boundaries))
    if not result:
        raise ValueError('词边界资产为空')
    return result

def title_result(source, boundaries, table, properties):
    if (len(boundaries) < 2 or boundaries[0] != 0 or boundaries[-1] != len(source)
            or any(a >= b for a, b in zip(boundaries, boundaries[1:]))):
        raise ValueError('无效词边界序列')
    result = []
    for start, end in zip(boundaries, boundaries[1:]):
        first = True
        for index in range(start, end):
            char = source[index]
            if first and not properties['Cased'][ord(char)]:
                result.append(char)
                continue
            if first:
                result.append(table.get(ord(char), (char,) * 4)[2])
                first = False
            elif char == '\u03a3' and final_sigma(source, index, properties):
                result.append('\u03c2')
            else:
                result.append(table.get(ord(char), (char,) * 4)[1])
    return ''.join(result)

def words_oracle(files, word_text, output):
    table, properties = mappings(files)
    rows = parse_words(word_text)
    cases = []
    for line, source, boundaries in rows:
        cases.append((line, 2, source, title_result(source, boundaries, table, properties)))
        for operation in (0, 1, 3):
            cases.append((line, operation, source, context_result(source, operation, table, properties)))
    with Path(output).open('xb') as stream:
        stream.write(struct.pack('>II', 0x50535731, len(cases)))
        for line, operation, source, expected in cases:
            stream.write(struct.pack('>IB', line, operation))
            encode_text(stream, source)
            encode_text(stream, expected)
    return cases
