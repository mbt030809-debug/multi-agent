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
