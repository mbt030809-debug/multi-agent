"""두 기기가 같은 페이지에 사실을 더해 rebase 가 충돌할 때 양쪽 기록을 모두 살려 합친다.

log.md·index.md 는 git 의 union 병합(info/attributes)이 처리하고, 여기서는 사실 페이지만 다룬다.
합치는 규칙: 원격(upstream) 파일을 바탕으로 두고, 로컬 커밋이 더한 사실은 새 번호를 붙여 덧붙이며,
로컬 커밋이 끝낸 사실은 원격이 그 줄을 안 바꿨을 때만 끝낸다. 그 밖의 변경은 합치지 않는다(None).
"""
import re

from . import store

_ID_RE = re.compile(r"^- \[f(\d+)\] ")
_BY_RE = re.compile(r"(\| 대체: f)(\d+)$")


def _split(text):
    """(사실 줄 {id: 번호를 뺀 내용}, 사실이 아닌 줄 목록). 번호가 겹치면 None"""
    facts, other = {}, []
    for line in text.splitlines():
        m = _ID_RE.match(line)
        if m and store._FACT_RE.match(line):
            if int(m.group(1)) in facts:
                return None
            facts[int(m.group(1))] = line[m.end():]
        else:
            other.append(line)
    return facts, other


def merge_page(base, upstream, local):
    """(합친 글, [(옛 번호, 새 번호)]) 또는 합칠 수 없으면 None. base 는 양쪽이 새로 만든 페이지면 ''."""
    b, u, l = _split(base), _split(upstream), _split(local)
    if b is None or u is None or l is None:
        return None
    (bf, bo), (uf, uo), (lf, lo) = b, u, l
    meaningful = lambda lines: [x for x in lines if x.strip()]  # noqa: E731
    # 본문(사실이 아닌 줄)은 로컬이 안 바꿨거나 원격과 같아야 함. 새 페이지는 제목 줄이 같아야 함
    if meaningful(lo) not in (meaningful(bo), meaningful(uo)):
        return None
    if any(i not in lf for i in bf):
        return None  # 로컬이 사실 줄을 지움
    upstream_by_body = {body: i for i, body in uf.items()}
    mapping, added = {}, []
    next_id = max([0, *uf]) + 1
    for i in sorted(lf):
        if i in bf:
            if bf[i] in upstream_by_body:
                mapping[i] = upstream_by_body[bf[i]]
            continue
        if lf[i] in upstream_by_body:
            mapping[i] = upstream_by_body[lf[i]]  # 같은 줄이 이미 원격에 있음
            continue
        mapping[i] = next_id
        added.append(i)
        next_id += 1

    def remap(body):
        return _BY_RE.sub(lambda m: m.group(1) + str(mapping.get(int(m.group(2)), int(m.group(2)))), body)

    result = dict(uf)
    for i in bf:
        if lf[i] != bf[i]:
            target = mapping.get(i)
            if target is None:
                return None  # 양쪽이 같은 사실을 바꿈
            result[target] = remap(lf[i])
    for i in added:
        result[mapping[i]] = remap(lf[i])

    out, seen = [], set()
    for line in upstream.splitlines():
        m = _ID_RE.match(line)
        if m and int(m.group(1)) in result and store._FACT_RE.match(line):
            seen.add(int(m.group(1)))
            line = f"- [f{m.group(1)}] {result[int(m.group(1))]}"
        out.append(line)
    out += [f"- [f{i}] {result[i]}" for i in sorted(result) if i not in seen]
    renumbered = [(f"f{i}", f"f{mapping[i]}") for i in added if mapping[i] != i]
    return "\n".join(out) + "\n", renumbered
