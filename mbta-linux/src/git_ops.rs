use std::path::Path;
use std::process::Command;

#[derive(Debug, Clone)]
pub struct GitWorktreeInfo {
    pub path: String,
    pub branch: String,
    pub head: String,
}

#[derive(Debug, Clone, Default)]
pub struct GitWorkspaceStatus {
    pub is_repo: bool,
    pub branch: String,
    pub short_status: String,
    pub worktrees: Vec<GitWorktreeInfo>,
    pub error: String,
}

pub fn inspect_git_workspace(dir: &str) -> GitWorkspaceStatus {
    let mut info = GitWorkspaceStatus::default();
    if dir.trim().is_empty() || !Path::new(dir.trim()).is_dir() {
        info.error = "유효한 폴더 경로가 아닙니다.".to_string();
        return info;
    }

    let status_out = Command::new("git")
        .args(["status", "--short", "-b"])
        .current_dir(dir)
        .output();

    match status_out {
        Ok(out) if out.status.success() => {
            info.is_repo = true;
            let text = String::from_utf8_lossy(&out.stdout).to_string();
            let mut lines = text.lines();
            if let Some(first) = lines.next() {
                info.branch = first.trim_start_matches("## ").trim().to_string();
            }
            info.short_status = lines.collect::<Vec<_>>().join("\n");
        }
        Ok(out) => {
            info.error = String::from_utf8_lossy(&out.stderr).trim().to_string();
            return info;
        }
        Err(e) => {
            info.error = format!("git 실행 실패: {}", e);
            return info;
        }
    }

    if let Ok(wt_out) = Command::new("git")
        .args(["worktree", "list", "--porcelain"])
        .current_dir(dir)
        .output()
    {
        if wt_out.status.success() {
            let text = String::from_utf8_lossy(&wt_out.stdout);
            let mut cur_path = String::new();
            let mut cur_head = String::new();
            let mut cur_branch = String::new();
            for line in text.lines() {
                if let Some(p) = line.strip_prefix("worktree ") {
                    if !cur_path.is_empty() {
                        info.worktrees.push(GitWorktreeInfo {
                            path: cur_path.clone(),
                            branch: cur_branch.clone(),
                            head: cur_head.clone(),
                        });
                    }
                    cur_path = p.trim().to_string();
                    cur_head.clear();
                    cur_branch.clear();
                } else if let Some(h) = line.strip_prefix("HEAD ") {
                    cur_head = h.trim().chars().take(8).collect();
                } else if let Some(b) = line.strip_prefix("branch ") {
                    cur_branch = b
                        .trim()
                        .strip_prefix("refs/heads/")
                        .unwrap_or(b.trim())
                        .to_string();
                }
            }
            if !cur_path.is_empty() {
                info.worktrees.push(GitWorktreeInfo {
                    path: cur_path,
                    branch: cur_branch,
                    head: cur_head,
                });
            }
        }
    }

    info
}

pub fn create_worktree(base_dir: &str, branch: &str, target_path: &str) -> Result<String, String> {
    let out = Command::new("git")
        .args(["worktree", "add", "-b", branch.trim(), target_path.trim()])
        .current_dir(base_dir)
        .output()
        .map_err(|e| format!("git 실행 실패: {}", e))?;

    if out.status.success() {
        Ok(format!("워크트리 생성 완료: {}", target_path.trim()))
    } else {
        Err(String::from_utf8_lossy(&out.stderr).trim().to_string())
    }
}

/// 새 세션용 Worktree 를 `<root>/<이름>-<6자>` 에 `mbta/<이름>-<6자>` 가지로 만든다 (안드로이드 브리지와 같은 규칙).
pub fn create_session_worktree(base_dir: &str, title: &str, root: &Path) -> Result<String, String> {
    let safe: String = title
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || c == '_' || c == '-' { c } else { '-' })
        .collect();
    let safe = match safe.trim_matches('-') {
        "" => "session".to_string(),
        s => s.to_string(),
    };
    let suffix: String = uuid::Uuid::new_v4().simple().to_string().chars().take(6).collect();
    std::fs::create_dir_all(root).map_err(|e| format!("폴더를 만들지 못했습니다: {}", e))?;
    let path = root.join(format!("{}-{}", safe, suffix)).to_string_lossy().to_string();
    let branch = format!("mbta/{}-{}", safe, suffix);
    let out = Command::new("git")
        .args(["-C", base_dir, "worktree", "add", "-b", &branch, &path])
        .output()
        .map_err(|e| format!("git 실행 실패: {}", e))?;
    if out.status.success() {
        Ok(path)
    } else {
        Err(String::from_utf8_lossy(&out.stderr).trim().to_string())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn session_worktree_uses_safe_name_and_new_branch() {
        if Command::new("git").arg("--version").output().is_err() {
            eprintln!("git 이 없어 건너뜀");
            return;
        }
        let base = std::env::temp_dir().join(format!("bh-wt-{}", uuid::Uuid::new_v4().simple()));
        let repo = base.join("repo");
        std::fs::create_dir_all(&repo).unwrap();
        let git = |args: &[&str]| {
            Command::new("git").arg("-C").arg(&repo).args(args).output().unwrap().status.success()
        };
        assert!(git(&["init", "-q"]));
        assert!(git(&["-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "--allow-empty", "-m", "x"]));
        let path = create_session_worktree(repo.to_str().unwrap(), "UI 수정!", &base.join("wt")).unwrap();
        let name = Path::new(&path).file_name().unwrap().to_str().unwrap().to_string();
        assert!(name.starts_with("UI-") && name.len() == "UI-".len() + 6, "{}", name);
        assert!(Path::new(&path).join(".git").exists());
        assert!(git(&["rev-parse", "--verify", &format!("mbta/{}", name)]));
        // git 저장소가 아니면 실패를 알린다
        assert!(create_session_worktree(base.to_str().unwrap(), "x", &base.join("wt")).is_err());
    }
}
