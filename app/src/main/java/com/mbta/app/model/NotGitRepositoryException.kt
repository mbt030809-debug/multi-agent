package com.mbta.app.model

/** 작업 폴더가 git 저장소가 아니어서 변경 목록을 낼 수 없음 (git 명령 오류와 구분) */
class NotGitRepositoryException : Exception("git 저장소가 아닙니다")
