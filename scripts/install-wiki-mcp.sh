#!/usr/bin/env bash
set -euo pipefail

# MbtA Wiki MCP (mbta-wiki) Linux & Termux 설치 / Claude Code 연동 스크립트
# - `claude mcp add` 자동 등록 및 `.mcp.json` 생성·병합 지원
# - `~/.config/mbta-wiki/config.json` 공유 설정 자동 초기화/갱신

REPO="mbt030809-debug/multi-agent"
RELEASE_TAG="wiki-desktop-latest"
SERVER_NAME="mbta-wiki"
SCOPE="user"
INSTALL_DIR="${HOME}/.local/bin"
CONFIG_FILE="${HOME}/.config/mbta-wiki/config.json"

BIN_PATH=""
WIKI_DIR=""
RAW_DIR=""
DB_PATH=""
DO_INSTALL=1
DO_DOWNLOAD=0
DO_BUILD=0
DO_CLAUDE=1
DO_MCP_JSON=0
MCP_JSON_PATH="./.mcp.json"
PASS_ENV=0
CHECK_ONLY=0
DRY_RUN=0
EXPLICIT_PATHS=0

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." 2>/dev/null && pwd || echo "${SCRIPT_DIR}")"

usage() {
  cat <<'EOF'
Usage: install-wiki-mcp.sh [OPTIONS]

Linux(x86_64/aarch64) 및 Termux에서 mbta-wiki MCP 서버를 설치하고
Claude Code(`claude mcp add` 및 `.mcp.json`)에 등록합니다.

Options:
  --bin PATH           사용할 mbta-wiki 바이너리 경로 직접 지정
  --install-dir DIR    바이너리 설치 디렉터리 (기본: ~/.local/bin)
  --no-install         바이너리를 설치 디렉터리로 복사하지 않고 감지 경로 사용
  --download           GitHub Releases(wiki-desktop-latest)에서 현재 아키텍처 바이너리 다운로드
  --build              로컬 mbta-wiki-rs를 cargo build --release로 빌드
  --wiki-dir DIR       위키(wiki/) 디렉터리 경로 설정
  --raw-dir DIR        원문(raw/) 디렉터리 경로 설정
  --db PATH            SQLite FTS5 인덱스 DB 경로 설정
  --scope SCOPE        claude mcp add 범위: user | local | project (기본: user)
  --mcp-json [PATH]    .mcp.json 자동 생성/병합 (PATH 생략 시 ./.mcp.json)
  --no-claude          claude mcp add 실행 생략 (.mcp.json만 생성할 때)
  --pass-env           MCP 등록 시 MBTA_WIKI_DIR/DB/RAW_DIR 환경변수 명시 포함
  --name NAME          MCP 서버 이름 (기본: mbta-wiki)
  --check              현재 바이너리/설정/Claude MCP 등록 상태 점검
  --dry-run            실제 변경 없이 실행 예정 작업만 출력
  -h, --help           도움말 출력

Examples:
  ./scripts/install-wiki-mcp.sh
  ./scripts/install-wiki-mcp.sh --download --mcp-json
  ./scripts/install-wiki-mcp.sh --build --wiki-dir ~/vault/wiki --db ~/.local/share/mbta/wiki-index.db
  ./scripts/install-wiki-mcp.sh --no-claude --mcp-json ./.mcp.json
EOF
}

log() { printf '[mbta-wiki] %s\n' "$*"; }
warn() { printf '[mbta-wiki] WARN: %s\n' "$*" >&2; }
err() { printf '[mbta-wiki] ERROR: %s\n' "$*" >&2; exit 1; }

while [[ $# -gt 0 ]]; do
  case "$1" in
    --bin)
      [[ $# -ge 2 ]] || err "--bin 값이 필요합니다"
      BIN_PATH="$2"; shift 2 ;;
    --install-dir)
      [[ $# -ge 2 ]] || err "--install-dir 값이 필요합니다"
      INSTALL_DIR="$2"; shift 2 ;;
    --no-install)
      DO_INSTALL=0; shift ;;
    --download)
      DO_DOWNLOAD=1; shift ;;
    --build)
      DO_BUILD=1; shift ;;
    --wiki-dir)
      [[ $# -ge 2 ]] || err "--wiki-dir 값이 필요합니다"
      WIKI_DIR="$2"; EXPLICIT_PATHS=1; shift 2 ;;
    --raw-dir)
      [[ $# -ge 2 ]] || err "--raw-dir 값이 필요합니다"
      RAW_DIR="$2"; EXPLICIT_PATHS=1; shift 2 ;;
    --db)
      [[ $# -ge 2 ]] || err "--db 값이 필요합니다"
      DB_PATH="$2"; EXPLICIT_PATHS=1; shift 2 ;;
    --scope)
      [[ $# -ge 2 ]] || err "--scope 값이 필요합니다"
      SCOPE="$2"; shift 2 ;;
    --mcp-json)
      DO_MCP_JSON=1
      if [[ $# -ge 2 && "${2}" != --* ]]; then
        MCP_JSON_PATH="$2"; shift 2
      else
        shift
      fi ;;
    --no-claude)
      DO_CLAUDE=0; shift ;;
    --pass-env)
      PASS_ENV=1; shift ;;
    --name)
      [[ $# -ge 2 ]] || err "--name 값이 필요합니다"
      SERVER_NAME="$2"; shift 2 ;;
    --check)
      CHECK_ONLY=1; shift ;;
    --dry-run)
      DRY_RUN=1; shift ;;
    -h|--help)
      usage; exit 0 ;;
    *)
      err "알 수 없는 옵션: $1 (--help 참고)" ;;
  esac
done

case "${SCOPE}" in
  user|local|project) ;;
  *) err "--scope 는 user | local | project 중 하나여야 합니다 (입력: ${SCOPE})" ;;
esac

detect_arch() {
  local m
  m="$(uname -m)"
  case "${m}" in
    x86_64|amd64) echo "x86_64" ;;
    aarch64|arm64) echo "aarch64" ;;
    *) echo "${m}" ;;
  esac
}

is_termux() {
  [[ "${PREFIX:-}" == *"com.termux"* ]] || [[ -d "/data/data/com.termux/files/usr" ]]
}

default_paths() {
  local def_wiki def_raw def_db
  if is_termux && [[ -d "${HOME}/storage/shared/MbtA-Vault/llm-wiki" ]]; then
    def_wiki="${HOME}/storage/shared/MbtA-Vault/llm-wiki/wiki"
    def_raw="${HOME}/storage/shared/MbtA-Vault/llm-wiki/raw"
  else
    def_wiki="${HOME}/.local/share/mbta/wiki"
    def_raw="${HOME}/.local/share/mbta/raw"
  fi
  def_db="${HOME}/.local/share/mbta/wiki-index.db"

  if [[ -f "${CONFIG_FILE}" ]] && command -v python3 >/dev/null 2>&1; then
    local existing
    existing="$(python3 - "${CONFIG_FILE}" <<'PY' 2>/dev/null || true
import json, sys
try:
    d = json.load(open(sys.argv[1], encoding="utf-8"))
    print(d.get("wiki_dir", ""))
    print(d.get("raw_dir", ""))
    print(d.get("db_path", ""))
except Exception:
    pass
PY
)"
    if [[ -n "${existing}" ]]; then
      local e_wiki e_raw e_db
      e_wiki="$(printf '%s\n' "${existing}" | sed -n '1p')"
      e_raw="$(printf '%s\n' "${existing}" | sed -n '2p')"
      e_db="$(printf '%s\n' "${existing}" | sed -n '3p')"
      [[ -n "${e_wiki}" ]] && def_wiki="${e_wiki}"
      [[ -n "${e_raw}" ]] && def_raw="${e_raw}"
      [[ -n "${e_db}" ]] && def_db="${e_db}"
    fi
  fi

  [[ -z "${WIKI_DIR}" ]] && WIKI_DIR="${def_wiki}"
  [[ -z "${RAW_DIR}" ]] && RAW_DIR="${def_raw}"
  [[ -z "${DB_PATH}" ]] && DB_PATH="${def_db}"
}

find_existing_bin() {
  local cand
  for cand in \
    "${BIN_PATH}" \
    "${SCRIPT_DIR}/mbta-wiki" \
    "${REPO_ROOT}/mbta-wiki-rs/target/release/mbta-wiki" \
    "${INSTALL_DIR}/mbta-wiki" \
    "$(command -v mbta-wiki 2>/dev/null || true)" \
    "${HOME}/.cargo/bin/mbta-wiki" \
    "/usr/local/bin/mbta-wiki"; do
    if [[ -n "${cand}" && -f "${cand}" && -x "${cand}" ]]; then
      printf '%s\n' "${cand}"
      return 0
    fi
  done
  return 1
}

download_binary() {
  local arch asset url tmpdir
  arch="$(detect_arch)"
  case "${arch}" in
    x86_64|aarch64) ;;
    *) err "지원하지 않는 아키텍처(${arch})입니다. --build 옵션을 사용하세요." ;;
  esac

  asset="MbtA-Wiki-Linux-${arch}-static.tar.gz"
  url="https://github.com/${REPO}/releases/download/${RELEASE_TAG}/${asset}"
  log "릴리즈 바이너리 다운로드: ${url}"

  if [[ "${DRY_RUN}" -eq 1 ]]; then
    BIN_PATH="${INSTALL_DIR}/mbta-wiki"
    return 0
  fi

  tmpdir="$(mktemp -d)"
  trap 'rm -rf "${tmpdir}"' RETURN
  if command -v curl >/dev/null 2>&1; then
    curl -fSL "${url}" -o "${tmpdir}/${asset}"
  elif command -v wget >/dev/null 2>&1; then
    wget -qO "${tmpdir}/${asset}" "${url}"
  else
    err "curl 또는 wget 이 필요합니다."
  fi

  tar -xzf "${tmpdir}/${asset}" -C "${tmpdir}"
  [[ -f "${tmpdir}/mbta-wiki" ]] || err "압축 파일에서 mbta-wiki 바이너리를 찾지 못했습니다."
  mkdir -p "${INSTALL_DIR}"
  install -m 755 "${tmpdir}/mbta-wiki" "${INSTALL_DIR}/mbta-wiki"
  BIN_PATH="${INSTALL_DIR}/mbta-wiki"
  log "설치 완료: ${BIN_PATH}"
}

build_binary() {
  local crate_dir="${REPO_ROOT}/mbta-wiki-rs"
  [[ -f "${crate_dir}/Cargo.toml" ]] || err "mbta-wiki-rs/Cargo.toml을 찾지 못했습니다: ${crate_dir}"
  command -v cargo >/dev/null 2>&1 || err "cargo(Rust)가 설치되어 있지 않습니다. --download 옵션을 사용하세요."
  log "mbta-wiki-rs 릴리즈 빌드 시작..."
  if [[ "${DRY_RUN}" -eq 1 ]]; then
    BIN_PATH="${crate_dir}/target/release/mbta-wiki"
    return 0
  fi
  (cd "${crate_dir}" && cargo build --release)
  BIN_PATH="${crate_dir}/target/release/mbta-wiki"
}

write_shared_config() {
  if [[ -f "${CONFIG_FILE}" && "${EXPLICIT_PATHS}" -eq 0 ]]; then
    log "기존 공유 설정 유지: ${CONFIG_FILE}"
    return 0
  fi
  if [[ "${DRY_RUN}" -eq 1 ]]; then
    log "[dry-run] 공유 설정 기록: ${CONFIG_FILE} (wiki=${WIKI_DIR}, raw=${RAW_DIR}, db=${DB_PATH})"
    return 0
  fi
  mkdir -p "$(dirname "${CONFIG_FILE}")"
  if command -v python3 >/dev/null 2>&1; then
    python3 - "${CONFIG_FILE}" "${WIKI_DIR}" "${RAW_DIR}" "${DB_PATH}" <<'PY'
import json, os, sys
path, wiki_dir, raw_dir, db_path = sys.argv[1:5]
data = {}
if os.path.isfile(path):
    try:
        data = json.load(open(path, encoding="utf-8"))
    except Exception:
        data = {}
data["wiki_dir"] = wiki_dir
data["raw_dir"] = raw_dir
data["db_path"] = db_path
data.setdefault("claude_model", "")
with open(path, "w", encoding="utf-8") as f:
    json.dump(data, f, ensure_ascii=False, indent=2)
    f.write("\n")
PY
  else
    cat > "${CONFIG_FILE}" <<EOF
{
  "wiki_dir": "${WIKI_DIR}",
  "raw_dir": "${RAW_DIR}",
  "db_path": "${DB_PATH}",
  "claude_model": ""
}
EOF
  fi
  log "공유 설정 저장: ${CONFIG_FILE}"
}

write_mcp_json() {
  local target_bin="$1"
  local include_env="$2"

  if [[ "${DRY_RUN}" -eq 1 ]]; then
    log "[dry-run] .mcp.json 갱신: ${MCP_JSON_PATH} (server=${SERVER_NAME}, cmd=${target_bin}, pass_env=${include_env})"
    return 0
  fi

  mkdir -p "$(dirname "${MCP_JSON_PATH}")"
  if command -v python3 >/dev/null 2>&1; then
    python3 - "${MCP_JSON_PATH}" "${SERVER_NAME}" "${target_bin}" "${include_env}" "${WIKI_DIR}" "${RAW_DIR}" "${DB_PATH}" <<'PY'
import json, os, sys
path, name, cmd_bin, include_env, wiki_dir, raw_dir, db_path = sys.argv[1:8]
doc = {}
if os.path.isfile(path):
    try:
        doc = json.load(open(path, encoding="utf-8"))
    except Exception:
        doc = {}
if not isinstance(doc, dict):
    doc = {}
servers = doc.setdefault("mcpServers", {})
entry = {
    "command": cmd_bin,
    "args": ["mcp"],
}
if include_env == "1":
    entry["env"] = {
        "MBTA_WIKI_DIR": wiki_dir,
        "MBTA_RAW_DIR": raw_dir,
        "MBTA_WIKI_DB": db_path,
    }
servers[name] = entry
with open(path, "w", encoding="utf-8") as f:
    json.dump(doc, f, ensure_ascii=False, indent=2)
    f.write("\n")
PY
  else
    if [[ "${include_env}" == "1" ]]; then
      cat > "${MCP_JSON_PATH}" <<EOF
{
  "mcpServers": {
    "${SERVER_NAME}": {
      "command": "${target_bin}",
      "args": ["mcp"],
      "env": {
        "MBTA_WIKI_DIR": "${WIKI_DIR}",
        "MBTA_RAW_DIR": "${RAW_DIR}",
        "MBTA_WIKI_DB": "${DB_PATH}"
      }
    }
  }
}
EOF
    else
      cat > "${MCP_JSON_PATH}" <<EOF
{
  "mcpServers": {
    "${SERVER_NAME}": {
      "command": "${target_bin}",
      "args": ["mcp"]
    }
  }
}
EOF
    fi
  fi
  log ".mcp.json 저장 완료: ${MCP_JSON_PATH}"
}

register_claude_mcp() {
  local target_bin="$1"
  local include_env="$2"

  if ! command -v claude >/dev/null 2>&1; then
    warn "Claude Code CLI(claude)가 PATH에서 감지되지 않았습니다."
    if [[ "${DO_MCP_JSON}" -eq 0 ]]; then
      log "대신 ./.mcp.json 을 자동 생성합니다. (추후 claude 설치 후 바로 인식됩니다)"
      write_mcp_json "${target_bin}" "${include_env}"
    fi
    return 0
  fi

  local -a add_cmd=(claude mcp add -s "${SCOPE}" "${SERVER_NAME}")
  if [[ "${include_env}" == "1" ]]; then
    add_cmd+=(-e "MBTA_WIKI_DIR=${WIKI_DIR}" -e "MBTA_RAW_DIR=${RAW_DIR}" -e "MBTA_WIKI_DB=${DB_PATH}")
  fi
  add_cmd+=(-- "${target_bin}" mcp)

  if [[ "${DRY_RUN}" -eq 1 ]]; then
    log "[dry-run] claude mcp remove -s ${SCOPE} ${SERVER_NAME} || true"
    log "[dry-run] ${add_cmd[*]}"
    return 0
  fi

  claude mcp remove -s "${SCOPE}" "${SERVER_NAME}" >/dev/null 2>&1 || true
  "${add_cmd[@]}"
  log "Claude Code MCP 등록 완료 (scope=${SCOPE}, server=${SERVER_NAME})"
}

run_check() {
  local arch found_bin
  arch="$(detect_arch)"
  log "환경: OS=$(uname -s), ARCH=${arch}, Termux=$(is_termux && echo yes || echo no)"
  if found_bin="$(find_existing_bin)"; then
    log "바이너리: ${found_bin}"
    "${found_bin}" --version 2>/dev/null || true
  else
    warn "mbta-wiki 바이너리 미감지 (--download 또는 --build 사용)"
  fi
  if [[ -f "${CONFIG_FILE}" ]]; then
    log "공유 설정(${CONFIG_FILE}):"
    cat "${CONFIG_FILE}"
  else
    warn "공유 설정 없음: ${CONFIG_FILE}"
  fi
  if command -v claude >/dev/null 2>&1; then
    log "Claude CLI: $(claude --version 2>/dev/null || echo detected)"
    claude mcp list 2>/dev/null | grep -i "${SERVER_NAME}" || warn "claude mcp list에 ${SERVER_NAME} 미등록"
  else
    warn "Claude CLI(claude) 미설치"
  fi
  if [[ -f "${MCP_JSON_PATH}" ]]; then
    log ".mcp.json 존재: ${MCP_JSON_PATH}"
  fi
}

main() {
  default_paths

  if [[ "${CHECK_ONLY}" -eq 1 ]]; then
    run_check
    exit 0
  fi

  if [[ "${DO_DOWNLOAD}" -eq 1 ]]; then
    download_binary
  elif [[ "${DO_BUILD}" -eq 1 ]]; then
    build_binary
  else
    if found="$(find_existing_bin)"; then
      BIN_PATH="${found}"
    else
      err "mbta-wiki 바이너리를 찾지 못했습니다. --download(릴리즈 받기), --build(로컬 빌드), 또는 --bin PATH 옵션을 사용하세요."
    fi
  fi

  local final_bin="${BIN_PATH}"
  if [[ "${DO_INSTALL}" -eq 1 && "${BIN_PATH}" != "${INSTALL_DIR}/mbta-wiki" ]]; then
    if [[ "${DRY_RUN}" -eq 1 ]]; then
      log "[dry-run] install -Dm755 ${BIN_PATH} ${INSTALL_DIR}/mbta-wiki"
    else
      mkdir -p "${INSTALL_DIR}"
      install -m 755 "${BIN_PATH}" "${INSTALL_DIR}/mbta-wiki"
      log "바이너리 설치: ${INSTALL_DIR}/mbta-wiki"
    fi
    final_bin="${INSTALL_DIR}/mbta-wiki"
  fi

  write_shared_config

  local include_env="0"
  if [[ "${PASS_ENV}" -eq 1 || "${EXPLICIT_PATHS}" -eq 1 ]]; then
    include_env="1"
  fi

  if [[ "${DO_CLAUDE}" -eq 1 ]]; then
    register_claude_mcp "${final_bin}" "${include_env}"
  fi

  if [[ "${DO_MCP_JSON}" -eq 1 ]]; then
    write_mcp_json "${final_bin}" "${include_env}"
  fi

  if [[ ":${PATH}:" != *":${INSTALL_DIR}:"* && "${DO_INSTALL}" -eq 1 ]]; then
    warn "${INSTALL_DIR} 가 PATH에 없습니다. 셸 설정에 'export PATH=\"${INSTALL_DIR}:\$PATH\"' 추가를 권장합니다."
  fi

  log "완료! 확인 명령: claude mcp list  /  ${final_bin} list"
}

main
