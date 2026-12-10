//! LaTeX 수식을 읽기 쉬운 유니코드 글자로 바꾼다 (그림 조판이 아닌 근사 표시).

const SYMBOLS: &[(&str, &str)] = &[
    ("alpha", "α"), ("beta", "β"), ("gamma", "γ"), ("delta", "δ"), ("epsilon", "ε"), ("theta", "θ"),
    ("lambda", "λ"), ("mu", "μ"), ("pi", "π"), ("rho", "ρ"), ("sigma", "σ"), ("tau", "τ"), ("phi", "φ"),
    ("omega", "ω"), ("Delta", "Δ"), ("Gamma", "Γ"), ("Sigma", "Σ"), ("Omega", "Ω"), ("Pi", "Π"),
    ("times", "×"), ("cdot", "·"), ("div", "÷"), ("pm", "±"), ("leq", "≤"), ("le", "≤"), ("geq", "≥"),
    ("ge", "≥"), ("neq", "≠"), ("ne", "≠"), ("approx", "≈"), ("equiv", "≡"), ("infty", "∞"),
    ("sum", "∑"), ("prod", "∏"), ("int", "∫"), ("partial", "∂"), ("nabla", "∇"), ("to", "→"),
    ("rightarrow", "→"), ("leftarrow", "←"), ("Rightarrow", "⇒"), ("Leftrightarrow", "⇔"),
    ("in", "∈"), ("subset", "⊂"), ("cup", "∪"), ("cap", "∩"), ("forall", "∀"), ("exists", "∃"),
    ("ldots", "…"), ("cdots", "⋯"), ("quad", "  "), ("left", ""), ("right", ""), ("log", "log"),
    ("ln", "ln"), ("sin", "sin"), ("cos", "cos"), ("tan", "tan"), ("lim", "lim"), ("max", "max"),
    ("min", "min"),
];

/// `{...}` 또는 글자 하나를 읽는다.
fn argument(chars: &[char], i: &mut usize) -> String {
    while chars.get(*i) == Some(&' ') {
        *i += 1;
    }
    if chars.get(*i) != Some(&'{') {
        let mut one = String::new();
        if chars.get(*i) == Some(&'\\') {
            one.push('\\');
            *i += 1;
            while chars.get(*i).is_some_and(|c| c.is_ascii_alphabetic()) {
                one.push(chars[*i]);
                *i += 1;
            }
        } else if let Some(c) = chars.get(*i) {
            one.push(*c);
            *i += 1;
        }
        return one;
    }
    let (start, mut depth) = (*i + 1, 0);
    while *i < chars.len() {
        match chars[*i] {
            '{' => depth += 1,
            '}' => {
                depth -= 1;
                if depth == 0 {
                    *i += 1;
                    return chars[start..*i - 1].iter().collect();
                }
            }
            _ => {}
        }
        *i += 1;
    }
    chars[start.min(chars.len())..].iter().collect()
}

fn script(text: &str, sup: bool) -> String {
    let (from, to) = if sup {
        ("0123456789+-=()ni", "⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁼⁽⁾ⁿⁱ")
    } else {
        ("0123456789+-=()", "₀₁₂₃₄₅₆₇₈₉₊₋₌₍₎")
    };
    let mapped: Option<String> = text
        .chars()
        .map(|c| from.chars().position(|f| f == c).and_then(|p| to.chars().nth(p)))
        .collect();
    mapped.unwrap_or_else(|| {
        let mark = if sup { '^' } else { '_' };
        if text.chars().count() == 1 {
            format!("{}{}", mark, text)
        } else {
            format!("{}({})", mark, text)
        }
    })
}

fn group(text: String) -> String {
    if text.chars().count() > 1 {
        format!("({})", text)
    } else {
        text
    }
}

pub fn to_unicode(tex: &str) -> String {
    let chars: Vec<char> = tex.chars().collect();
    let mut out = String::new();
    let mut i = 0;
    while i < chars.len() {
        match chars[i] {
            '\\' => {
                i += 1;
                let start = i;
                while chars.get(i).is_some_and(|c| c.is_ascii_alphabetic()) {
                    i += 1;
                }
                let name: String = chars[start..i].iter().collect();
                match name.as_str() {
                    "" => {
                        // \\ 는 줄바꿈, \{ \} \$ \% 는 그 글자
                        match chars.get(i) {
                            Some('\\') => out.push('\n'),
                            Some(',') | Some(';') => out.push(' '),
                            Some(c) => out.push(*c),
                            None => {}
                        }
                        i += 1;
                    }
                    "frac" | "dfrac" | "tfrac" => {
                        let a = group(to_unicode(&argument(&chars, &mut i)));
                        let b = group(to_unicode(&argument(&chars, &mut i)));
                        out.push_str(&format!("{}/{}", a, b));
                    }
                    "sqrt" => {
                        let a = group(to_unicode(&argument(&chars, &mut i)));
                        out.push('√');
                        out.push_str(&a);
                    }
                    "text" | "mathrm" | "mathbf" | "mathit" | "operatorname" => {
                        out.push_str(&argument(&chars, &mut i));
                    }
                    _ => match SYMBOLS.iter().find(|(k, _)| *k == name) {
                        Some((_, v)) => out.push_str(v),
                        None => {
                            out.push('\\');
                            out.push_str(&name);
                        }
                    },
                }
            }
            '^' | '_' => {
                let sup = chars[i] == '^';
                i += 1;
                let a = to_unicode(&argument(&chars, &mut i));
                out.push_str(&script(&a, sup));
            }
            '{' | '}' => i += 1,
            c => {
                out.push(c);
                i += 1;
            }
        }
    }
    out
}

/// 문장 속 `\(..\)` 와 `$..$` 를 바꾼다. 금액($5)과 코드(`..`)는 건드리지 않는다.
pub fn inline(line: &str) -> String {
    line.split('`')
        .enumerate()
        .map(|(i, part)| if i % 2 == 0 { inline_plain(part) } else { part.to_string() })
        .collect::<Vec<_>>()
        .join("`")
}

fn inline_plain(text: &str) -> String {
    let mut out = String::new();
    let mut rest = text;
    loop {
        let paren = rest.find("\\(").map(|i| (i, "\\(", "\\)"));
        let dollar = rest.find('$').map(|i| (i, "$", "$"));
        let Some((at, open, close)) = [paren, dollar].into_iter().flatten().min_by_key(|x| x.0) else {
            break;
        };
        let body_start = at + open.len();
        let Some(len) = rest[body_start..].find(close) else {
            break;
        };
        let body = &rest[body_start..body_start + len];
        let is_math = open != "$" || body.contains(['\\', '^', '_', '=']);
        out.push_str(&rest[..at]);
        if is_math {
            out.push_str(&to_unicode(body));
            rest = &rest[body_start + len + close.len()..];
        } else {
            out.push_str(open);
            rest = &rest[body_start..];
        }
    }
    out.push_str(rest);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn converts_common_latex() {
        assert_eq!(to_unicode(r"\frac{a+b}{2} \times \sqrt{x} + y^2 + x_{10}"), "(a+b)/2 × √x + y² + x₁₀");
    }

    #[test]
    fn keeps_money_and_code() {
        assert_eq!(inline("가격 $5 와 $10"), "가격 $5 와 $10");
        assert_eq!(inline(r"`$a_1$` 그리고 $a_1$"), "`$a_1$` 그리고 a₁");
    }
}
