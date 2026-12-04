"""用独立 Maven 工程的测试原件核对 R6RS 章节、声明及义务映射。"""
import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]


def normalized(text):
    return re.sub(r'\s+', ' ', text.replace('\u200c', ' ')).strip()


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def need(value, message):
    if not value:
        raise ValueError(message)


def local(root, name):
    path = PurePosixPath(name)
    need(bool(name) and not path.is_absolute() and '..' not in path.parts, '需要项目内相对路径: ' + name)
    result = root / name
    need(result.resolve().is_relative_to(root.resolve()), '路径越过根目录: ' + name)
    return result


def verify_mapping(mapping, index, root):
    need(mapping['schema_version'] == 1 and mapping['standard'] == 'R6RS', '未知映射格式')
    need(mapping['complete_conformance'] is False, '映射不能自行宣告完整符合性')
    sections = {row['url']: row for row in index['sections']}
    implementations, tests = mapping['implementations'], mapping['tests']
    for name, item in implementations.items():
        source = local(root, item['path']).read_text(encoding='utf-8')
        need(item['symbol'] in source, '实现入口已漂移: ' + name)
    for name, item in tests.items():
        source = local(root, item['path']).read_text(encoding='utf-8')
        need(re.search(r'\b' + re.escape(item['method']) + r'\s*\(', source), '测试方法已漂移: ' + name)
        need('package ' + item['class'].rsplit('.', 1)[0] + ';' in source, '测试包身份不同: ' + name)
        need(Path(item['path']).stem == item['class'].rsplit('.', 1)[1], '测试类身份不同: ' + name)
    seen = set()
    for row in mapping['obligations']:
        need(row['id'] not in seen, '重复义务: ' + row['id'])
        seen.add(row['id'])
        need(row['status'] in ('已映射', '待裁定', '待实现'), '未知人工审计状态')
        need(row['strength'] in ('要求', '建议', '实现政策'), '未知规范力度')
        need(row['section'] in sections, '章节不存在: ' + row['section'])
        quote = normalized(row['quote'])
        need(len(quote) >= 12 and quote in sections[row['section']]['text'], '原文引用不在冻结章节: ' + row['id'])
        need(bool(row['requirement']) and bool(row['rationale']), '缺少中文义务或人工裁定说明')
        need(bool(row['positive']) and bool(row['negative']), '必须记录正例和反例责任（可说明不适用）')
        need(row['implementation'] and all(k in implementations for k in row['implementation']), '缺少真实实现映射')
        need(all(k in tests for k in row['tests']), '缺少真实测试映射')
        if row['status'] == '已映射':
            need(bool(row['tests']), '已映射义务缺少方法级测试')
    need(bool(seen), '空义务映射')
    declarations = {row['id']: row for row in index['declarations']}
    seen_declarations = set()
    for row in mapping.get('declarations', []):
        identity = row['id']
        need(identity not in seen_declarations, '重复声明映射: ' + identity)
        seen_declarations.add(identity)
        need(identity in declarations, '声明不存在: ' + identity)
        need(row['signature'] == declarations[identity]['signature'], '声明调用形状不同: ' + identity)
        for direction in ('positive', 'negative'):
            aliases = row[direction]
            need(isinstance(aliases, list) and bool(aliases), '声明缺少正反例测试: ' + identity)
            need(all(alias in tests for alias in aliases), '声明缺少真实测试映射: ' + identity)
    return sections


REVIEWS = [
    ('r6rs-Z-H-3.html', None, '背景说明', [],
     '介绍、指导原则与致谢不增加独立接口；具体语义按后续规范章节验收。'),
    ('r6rs-Z-H-4.html', None, '概述交叉核对', ['general-semantics', 'base-object', 'base-numeric', 'core-syntax', 'library-invocation', 'syntax-object'],
     '概述的类型、位置、过程、宏、datum、续体及程序/库划分由对应正文合同核对；不把概述样例当作新增语法。'),
    ('r6rs-Z-H-5.html', None, '审计规则', ['general-semantics', 'implementation-limit', 'intrinsic-limit'],
     '按RFC2119区分must/should/may；实现限制、近似值及未指定行为按原力度裁定，不人为增加错误义务。'),
    ('r6rs-Z-H-6.html', None, '数值模型交叉核对', ['base-numeric', 'specialized-numeric', 'intrinsic-limit'],
     '数值塔与精确性正交，精确结果保持数学正确；支持binary64、无穷/NaN和负零。精确数65536位为公开的固有实现限制，触及时抛实现限制条件；不声称只有物理内存限制。'),
    ('r6rs-Z-H-7.html', ['Chapter 4 Lexical syntax and datum syntax', '4.1 Notation', '4.2.5 Booleans', '4.3 Datum syntax', '4.3.3 Vectors', '4.3.4 Bytevectors'],
     '词法与datum交叉核对', ['lexical', 'base-object', 'bytevector', 'core-syntax'],
     '三层语法、标量和布尔token、向量与字节向量的datum/表达式差异均按严格Reader核对；旧bootstrap不改变标准Reader。'),
    ('r6rs-Z-H-8.html', ['Chapter 5 Semantic concepts'], '章节导言', ['general-semantics'],
     '无额外正文义务；5.1至5.12各有独立总则及专项责任映射。'),
    ('r6rs-Z-H-9.html', ['Chapter 6 Entry format', '6.1 Syntax entries', '6.3 Implementation responsibilities', '6.4 Other kinds of entries', '6.5 Equivalent entries', '6.6 Evaluation examples', '6.7 Naming conventions'],
     '声明解释规则', ['core-syntax', 'condition-control', 'library-import', 'identifier-protocol', 'base-numeric'],
     '语法形状及显式检查责任优先于参数命名建议；辅助关键字独立使用拒绝；相同标准绑定可共同导入；不固定示例中未指定身份或近似最后一位。'),
    ('r6rs-Z-H-10.html', ['Chapter 7 Libraries', '7.3 Examples'], '库示例交叉核对', ['library-import', 'library-invocation'],
     '库导言与import/export示例按绑定身份、版本引用及阶段合同核对；版本匹配图片另行存证。'),
    ('r6rs-Z-H-11.html', ['Chapter 8 Top-level programs', '8.2 Top-level program semantics'], '程序语义交叉核对', ['top-level', 'file-program', 'general-semantics'],
     '顶层按源码顺序执行交错定义/表达式，前置表达式丢弃任意值数；定义区保持完整词法区域；参数由command-line暴露。'),
    ('r6rs-Z-H-12.html', None, '原始语法交叉核对', ['core-syntax', 'base-object', 'ordinary-binding', 'retained-input', 'syntax-object', 'identifier-protocol'],
     '常量/变量/调用不依赖额外关键字；空调用、未绑定变量、非过程和arity分别检查；宏支持点尾、裸标识符及set!，标记/替换保持词法绑定。'),
    ('r6rs-Z-H-14.html', ['Chapter 11 Base library', '11.1 Base types', '11.2 Definitions', '11.4 Expressions', '11.4.1 Quotation'],
     '基础对象与语法交叉核对', ['base-object', 'core-syntax', 'body', 'top-level', 'r5rs-mutable'],
     '基本类型互斥、空表独立、字面量与quote常量不可变；定义上下文及派生表达式按正文专项核对。'),
    ('r6rs-Z-H-14.html', ['11.7 Arithmetic', '11.7.2 Representability of infinities and NaNs', '11.7.3 Semantics of common operations', '11.7.3.1 Integer division', '11.7.3.2 Transcendental functions', '11.7.4 Numerical operations'],
     '数值公共语义交叉核对', ['base-numeric', 'specialized-numeric'],
     '支持IEEE非有限值，无需触发缺少表示条件；独立数学模型核对欧几里得/平衡余数、负零及复数主分支。正文公式图片已人工核对，近似算法不承诺全部输入正确舍入。'),
    ('r6rs-Z-H-14.html', ['11.20 Tail calls and tail contexts'], '尾上下文交叉核对', ['core-syntax', 'control-depth'],
     '33个尾上下文/内建尾调用合同、零/多值传播和100000尾递归已验证；深非尾控制受配置配额约束，无旧4096执行截断。'),
    ('r6rs-Z-H-15.html', None, '非规范附录', ['general-semantics', 'core-syntax', 'condition-control'],
     '附录明确为non-normative形式语义；用作值数、异常、wind、letrec测试设计依据，不要求VM采用同一归约系统或宣称机器证明。'),
    ('r6rs-Z-H-16.html', None, '参考派生定义', ['core-syntax', 'template', 'syntax-object'],
     '附录给出could/approximately的参考展开；本实现可直接编译，observable语义和尾位置按正文合同验收。'),
    ('r6rs-Z-H-17.html', None, '资料入口', [], '补充材料位置不增加语言实现义务。'),
    ('r6rs-Z-H-18.html', None, '综合例程', ['library-import', 'library-invocation', 'base-numeric', 'base-object'],
     'Runge-Kutta及无限流例程组合已有库/闭包/列表/数值机制；例程采用的R5RS惰性接口另由兼容库专项验证。'),
    ('r6rs-Z-H-19.html', None, '历史变更说明', ['general-semantics', 'r5rs-mutable'],
     'R5RS至R6RS的变更索引按当前规范正文执行，不把移除的旧语法或历史兼容承诺重新加入目标。'),
    ('r6rs-Z-H-20.html', None, '导航', [], '仅页面导航，无规范义务。'),
    ('r6rs-Z-H-21.html', None, '参考文献与索引', [], '引用及索引不增加独立过程、语法或运行期行为。'),
    ('r6rs-lib-Z-H-2.html', ['Chapter 1 Unicode'], 'Unicode导言', ['unicode', 'base-object'],
     '分类/大小写/正规化由Unicode合同覆盖；Unicode15.1是固定版本政策。'),
    ('r6rs-lib-Z-H-3.html', ['2.1 Endianness', '2.6 Operations on 32-bit integers', '2.7 Operations on 64-bit integers'],
     '字节向量交叉核对', ['bytevector'],
     '大小端、32/64位有符号/无符号、原生对齐、索引及重叠切片均在完整调用矩阵。原文s32/s64上界笔误按补码表示正文裁定，不默许截断。'),
    ('r6rs-lib-Z-H-7.html', ['Chapter 6 Records', '6.1 Mutability and equivalence of records'],
     '记录模型交叉核对', ['record', 'condition-control', 'base-object'],
     '单继承、nongenerative UID、密封/不透明及fresh实例位置由记录合同覆盖；字段可变性不改变同一实例身份。'),
    ('r6rs-lib-Z-H-8.html', ['Chapter 7 Exceptions and conditions', '7.2 Conditions'],
     '条件模型交叉核对', ['condition-control'],
     '异常控制与条件描述分开；继承和复合组件遵循条件合同，条件继承图另行存证。'),
    ('r6rs-lib-Z-H-9.html', ['Chapter 8 I/O', '8.1 Condition types', '8.2 Port I/O', '8.2.1 File names'],
     '端口/I/O公共语义交叉核对', ['condition-control', 'port', 'file-program'],
     '输入/输出/双向与二进制/文本正交；I/O层次、实际端口/filename/position对象及读写方向由合同覆盖；文件名采用操作系统路径字符串。'),
    ('r6rs-lib-Z-H-12.html', ['Chapter 11 Arithmetic', '11.1 Bitwise operations'],
     '专用数值导言', ['specialized-numeric', 'bitwise'],
     '无限补码的位0为最低位；字段为有限非负整数，fixnum/flonum另外依其各自范围与异常合同。'),
    ('r6rs-lib-Z-H-13.html', ['Chapter 12 syntax-case', '12.2 Syntax objects'],
     '语法对象模型交叉核对', ['syntax-object', 'pattern-binding', 'retained-input'],
     '标识符始终包装；转换器接收包装对象，可返回部分/全部展开的pair/vector结构；卫生信息与来源信息分开保留。'),
    ('r6rs-lib-Z-H-16.html', ['Chapter 15 Composite library'],
     '组合库交叉核对', ['library-import', 'library-invocation', 'r5rs-mutable'],
     '组合库导出分量库的run/expand绑定，排除eval、mutable-pairs、mutable-strings及r5rs；导出索引与26库身份单独校验。'),
]


def classify(index, mappings, reviews=REVIEWS):
    known = {Path(name).name.removeprefix('r6rs-').removesuffix('-obligations.json'): value
             for name, value in mappings.items()}
    direct = {}
    for name, mapping in mappings.items():
        for row in mapping['obligations']:
            need(row['status'] == '已映射', '仍有未裁定义务: ' + row['id'])
            direct.setdefault(row['section'], []).append(dict(mapping=name, obligation=row['id']))
    used, result = set(), []
    for section in index['sections']:
        if section['url'] in direct:
            classification, rationale, links = '专项正文审计', '采用已逐条核对的专项义务、实现政策与真实方法级证据。', direct[section['url']]
        else:
            page = section['url'].split('#')[0].rsplit('/', 1)[1]
            matched = [(i, item) for i, item in enumerate(reviews)
                       if item[0] == page and (item[1] is None or section['heading'] in item[1])]
            need(len(matched) == 1, '章节必须有唯一人工裁定: ' + section['url'])
            i, (_, headings, classification, groups, rationale) = matched[0]
            used.add(i)
            need(all(group in known for group in groups), '人工裁定引用的专项不存在')
            links = [dict(mapping=name, obligation=row['id'])
                     for name, mapping in mappings.items()
                     if Path(name).name.removeprefix('r6rs-').removesuffix('-obligations.json') in groups
                     for row in mapping['obligations']]
        result.append(dict(id=section['id'], url=section['url'], heading=section['heading'],
                           text_sha256=section['text_sha256'], classification=classification,
                           rationale=rationale, evidence=links, image_references=section['images']))
    need(used == set(range(len(reviews))), '存在未应用的人工章节裁定')
    declarations = {row['id'] for row in index['declarations']}
    linked = {row['id'] for mapping in mappings.values() for row in mapping.get('declarations', [])}
    need(linked == declarations, '声明形状未全部关联或出现额外声明')
    return result


def read_reports(directories):
    runtime_versions = set()
    methods = set()
    suites = set()
    for directory in directories:
        files = sorted(directory.glob("TEST-*.xml"))
        need(files, "缺少 Maven XML: " + str(directory))
        for path in files:
            suite = ET.parse(path).getroot()
            name = suite.attrib["name"]
            need(name not in suites, "重复测试套件: " + name)
            suites.add(name)
            props = suite.find("properties/property[@name='java.version']")
            need(props is not None, "缺少测试运行时: " + name)
            runtime_versions.add(props.attrib["value"])
            cases = suite.findall("testcase")
            need(len(cases) == int(suite.attrib["tests"]), "测试计数不一致: " + name)
            for key in ("errors", "failures", "skipped"):
                need(int(suite.attrib[key]) == 0, "测试未全部通过: " + name)
            for case in cases:
                method = (case.attrib["classname"], case.attrib["name"])
                need(not any(case.find(tag) is not None for tag in ("failure", "error", "skipped")),
                     "测试方法未通过: " + repr(method))
                need(method not in methods, "重复测试方法: " + repr(method))
                methods.add(method)
    need(len(runtime_versions) == 1, "每次复核只使用一个 JDK 的报告")
    return runtime_versions.pop(), methods


def verify(directories):
    standard = ROOT / "testkit/standard"
    raw = (standard / "index.json").read_bytes()
    index = json.loads(raw)
    reference = (ROOT / "docs/reference/r6rs-declarations.json").read_bytes()
    need(sha(reference) == index["reference_index_sha256"], "规范声明目录的摘要不一致")
    official = json.loads(reference)
    signatures = [(p["url"], sig) for p in official for sig in p["declarations"]]
    need(signatures == [(d["page"], d["signature"]) for d in index["declarations"]], "规范声明不一致")
    pages = {page["url"]: page["sha256"] for page in official}
    for section in index["sections"]:
        need(pages[section["url"].split("#")[0]] == section["page_sha256"], "章节来源不一致")
        need(sha(section["text"].encode()) == section["text_sha256"], "章节文本摘要不一致")
    version, methods = read_reports(directories)
    mappings = {}
    obligations = {}
    for path in sorted(standard.glob("*-obligations.json")):
        mapping = json.loads(path.read_text(encoding="utf-8"))
        need(mapping["traceability_sha256"] == sha(raw), "规范索引摘要不一致: " + path.name)
        verify_mapping(mapping, index, ROOT)
        for test in mapping["tests"].values():
            identity = (test["class"], test["method"])
            need(identity in methods, "缺少已通过的方法级原件: " + repr(identity))
        for row in mapping["obligations"]:
            need(row["id"] not in obligations, "重复义务: " + row["id"])
            obligations[row["id"]] = [
                [mapping["tests"][key]["class"], mapping["tests"][key]["method"]] for key in row["tests"]
            ]
        mappings[path.name] = mapping
    sections = classify(index, mappings)
    return dict(java=version, passed=True, complete_conformance=False, index_sha256=sha(raw),
                sections=sections, declarations=len(signatures), obligations=obligations, tests=len(methods))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reports", type=Path, nargs="+", required=True, help="同一构建的 Surefire 与 Failsafe XML 目录")
    parser.add_argument("--output", type=Path, required=True, help="写入新的 JSON 报告")
    args = parser.parse_args()
    report = verify(args.reports)
    with args.output.open("x", encoding="utf-8") as output:
        json.dump(report, output, indent=2, ensure_ascii=False)
        output.write("\n")


if __name__ == "__main__":
    main()
