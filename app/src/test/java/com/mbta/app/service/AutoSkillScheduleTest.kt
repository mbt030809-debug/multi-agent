package com.mbta.app.service

import com.mbta.app.model.ScheduleActionKind
import com.mbta.app.model.ScheduleRepeat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSkillScheduleTest {

    @Test
    fun buildAutoSkillWeeklyTask_schedulesEveryMondayAt0900() {
        val task = TaskScheduler.buildAutoSkillWeeklyTask(enabled = true)
        assertEquals(TaskScheduler.AUTO_SKILL_TASK_ID, task.id)
        assertTrue(task.enabled)
        assertEquals(ScheduleRepeat.WEEKLY, task.repeat)
        assertEquals(1, task.dayOfWeek)
        assertEquals(9, task.hour)
        assertEquals(0, task.minute)
        assertEquals(ScheduleActionKind.AI_PROMPT, task.actionKind)
        assertTrue(task.payload.contains("mbta-auto-skills.py list-hot"))
    }
}
