"""경량 온톨로지 규격: Class 6개, Predicate 6개(enum 검증), 페이지 Class 추론."""
import re

CLASSES = ("Project", "Feature", "Component", "Decision", "Bug", "Rule")
PREDICATES = ("depends_on", "part_of", "caused_by", "fixes", "supersedes", "constrained_by")

_PREDICATE_SET = frozenset(PREDICATES)
_BRACKET_RE = re.compile(r"^\[\[([^\[\]]+)\]\]$")


def infer_class(page):
    """폴더 규칙으로 페이지의 온톨로지 Class 를 추론한다. 안 맞으면 None."""
    p = (page or "").strip().replace("\\", "/").lower()
    if p.startswith("projects/"):
        return "Project"
    if p.startswith("concepts/"):
        return "Rule"
    return None


def validate_relation(relation):
    """relation(dict: {predicate, target}) 검증 후 (predicate, target) 반환.

    relation 이 None 또는 빈 dict 이면 None 반환(선택 인자).
    predicate 가 허용 목록에 없거나 target 이 비었으면 ValueError.
    """
    if relation is None or relation == {}:
        return None
    if not isinstance(relation, dict):
        raise ValueError("relation 은 {predicate, target} 객체여야 합니다")
    pred = str(relation.get("predicate") or "").strip()
    if pred not in _PREDICATE_SET:
        raise ValueError(f"허용되지 않은 관계(predicate): '{pred}'. 허용: {', '.join(PREDICATES)}")
    raw_target = str(relation.get("target") or "").strip()
    m = _BRACKET_RE.match(raw_target)
    if m:
        raw_target = m.group(1).strip()
    target = re.sub(r"[\r\n\t|\[\]]+", " ", raw_target).strip()
    if not target:
        raise ValueError("관계 대상(target)이 비었습니다")
    return pred, target
