package com.mbta.app.model

/**
 * 오케로 확정된 폴더의 메인인지: 폴더 메인이고 메인 AI 를 골랐거나(또는 예전 대화가 있음).
 * 메인 AI 를 아직 고르지 않은 폴더는 일반 폴더.
 */
fun isOrchMain(main: AgentSession?): Boolean =
    main != null && main.isFolderMain && (main.mainAiChosen || main.messages.isNotEmpty())
