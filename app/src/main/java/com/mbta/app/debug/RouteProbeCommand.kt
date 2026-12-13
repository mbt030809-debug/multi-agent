package com.mbta.app.debug

import android.content.Context
import com.mbta.app.agent.AppDirectPort
import com.mbta.app.orch.v2.BridgeRouterBackend
import com.mbta.app.orch.v2.ROUTER_PROBE_EXAMPLES
import com.mbta.app.orch.v2.Router
import com.mbta.app.orch.v2.runRouterProbe
import com.mbta.app.orch.v2.summarizeProbe
import java.io.File
import kotlinx.coroutines.runBlocking

/**
 * adb 진단 명령 `route_probe`: 라우터 측정 예문 30개를 브리지 라우터(haiku)로 한 건씩 보내고,
 * 지연·JSON 준수율·정확도를 `adbdiag/route_probe.json` 에 쓴다. 백그라운드 스레드에서 돌고, 명령 자체는 바로 돌아온다.
 * 전송은 DirectPort(AppDirectPort) 를 통해서만 한다. 실제 실행은 설치 뒤 adb 세션이 한다.
 */
object RouteProbeCommand {
    @Volatile private var running = false

    fun start(ctx: Context, log: DebugLog): DebugResult {
        if (running) return DebugResult(false, "route_probe 가 이미 실행 중")
        running = true
        Thread {
            val started = System.currentTimeMillis()
            try {
                val backend = BridgeRouterBackend { AppDirectPort().send(it) }
                val rows = runBlocking { runRouterProbe(Router(backend), ROUTER_PROBE_EXAMPLES) { System.currentTimeMillis() } }
                val s = summarizeProbe(rows)
                val dir = File(ctx.getExternalFilesDir(null), "adbdiag").apply { mkdirs() }
                File(dir, "route_probe.json").writeText(
                    buildString {
                        append("{\"startedMs\":$started,\"count\":${s.count},\"p50Ms\":${s.p50Ms},\"p95Ms\":${s.p95Ms},")
                        append("\"parseRate\":${s.parseRate},\"accuracy\":${s.accuracy},\"rows\":[")
                        append(rows.joinToString(",") { "{\"expected\":\"${it.expected}\",\"got\":\"${it.got}\",\"conf\":${it.conf},\"ms\":${it.ms},\"parsed\":${it.parsed}}" })
                        append("]}")
                    }
                )
                log.add("route_probe", "건수=${s.count} p50=${s.p50Ms}ms p95=${s.p95Ms}ms 준수=${s.parseRate} 정확도=${s.accuracy}")
            } catch (e: Exception) {
                log.add("route_probe", "실패: ${e.javaClass.simpleName}")
            } finally {
                running = false
            }
        }.start()
        return DebugResult(true, "route_probe 시작: ${ROUTER_PROBE_EXAMPLES.size}건, 결과는 adbdiag/route_probe.json")
    }
}
