package com.geomind.app

import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.TaskUpdateEngine
import com.geomind.app.ui.EditTaskDraft
import org.junit.Assert.*
import org.junit.Test

class ManualDeadlineTest {
    @Test fun changingDeadlineIsIndependentOfReminderAndSurvivesRebase() {
        val original = TaskEntity(title = "答辩", deadlineMillis = 2000L)
        val draft = EditTaskDraft(original)
        val later = original.copy(version = 2, deadlineMillis = 3000L)
        assertEquals(3000L, draft.rebase(later).current.deadline)
        val chosen = draft.copy(current = draft.current.copy(deadline = 4000L)).rebase(later)
        assertEquals(4000L, chosen.current.deadline)
        val saved = TaskUpdateEngine.applyManualEdit(later, newDeadlineMillis = chosen.current.deadline,
            knownPlaces = emptyList(), nowMillis = 1000L).updatedTask
        assertEquals(4000L, saved.deadlineMillis)
        assertNull(saved.remindAtMillis)
    }
}
