package com.dsh.unzip.ui.her

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerDiaryReliabilityTest {
    @Test
    fun `seven day scheduler honors transcript limit failure recovery and restart`() {
        var persistedLastDate: String? = null
        var persistedAttempts = 0
        val diaryDates = mutableSetOf<String>()
        var generatedDays = 0
        var totalAttempts = 0

        for (dayNumber in 1..7) {
            val day = LocalDate.of(2027, 1, dayNumber)
            val today = day.toString()
            val hasChat = dayNumber != 3 // no chat on day 3 must not generate a fabricated diary
            val attemptsToday = if (dayNumber == 4) 3 else 1 // day 4 fails twice, succeeds on third
            for (attempt in attemptsToday downTo 1) {
                val canAttempt = PrologueHerDiaryRunPlanner.shouldAttempt(
                    nowHour = 22,
                    today = today,
                    diaryDates = diaryDates,
                    hasTranscript = hasChat,
                    lastAttemptDate = persistedLastDate,
                    attempts = persistedAttempts
                )
                if (!canAttempt) break
                // A new process/worker starts each attempt with only persisted prefs + diary state.
                persistedAttempts = PrologueHerDiaryAttemptPolicy.nextAttempts(
                    persistedLastDate, persistedAttempts, today
                )
                persistedLastDate = today
                totalAttempts++
                if (attempt > 1) continue // simulate model failure
                diaryDates += today
                generatedDays++
            }
            // Same day, later tick after a successful generation: must not generate again.
            assertFalse(
                PrologueHerDiaryRunPlanner.shouldAttempt(
                    nowHour = 23,
                    today = today,
                    diaryDates = diaryDates,
                    hasTranscript = hasChat,
                    lastAttemptDate = persistedLastDate,
                    attempts = persistedAttempts
                )
            )
        }

        assertEquals(8, totalAttempts)
        assertEquals(6, generatedDays)
        assertTrue(diaryDates.contains("2027-01-01"))
        assertFalse(diaryDates.contains("2027-01-03"))
        assertTrue(diaryDates.contains("2027-01-04"))
        assertTrue(diaryDates.contains("2027-01-07"))
        assertEquals("2027-01-07", persistedLastDate)
        assertEquals(1, persistedAttempts)
    }

    @Test
    fun `before 2200 no transcript and attempt limit are rejected explicitly`() {
        assertEquals(
            "before_2200",
            PrologueHerDiaryRunPlanner.noAttemptReason(
                21, "2027-01-01", emptySet(), true, null, 0
            )
        )
        assertEquals(
            "no_transcript",
            PrologueHerDiaryRunPlanner.noAttemptReason(
                22, "2027-01-01", emptySet(), false, null, 0
            )
        )
        assertEquals(
            "diary_exists",
            PrologueHerDiaryRunPlanner.noAttemptReason(
                22, "2027-01-01", setOf("2027-01-01"), true, null, 0
            )
        )
        assertEquals(
            "attempt_limit",
            PrologueHerDiaryRunPlanner.noAttemptReason(
                22, "2027-01-01", emptySet(), true,
                "2027-01-01", PrologueHerDiaryAttemptPolicy.MAX_ATTEMPTS_PER_DAY
            )
        )
    }
}
