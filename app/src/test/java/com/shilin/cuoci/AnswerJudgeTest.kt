package com.shilin.cuoci

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerJudgeTest {

    private fun signals(
        word: String = "ratio",
        hasOptions: Boolean = true,
        selectedRows: Int = 0,
        explicitCorrect: Boolean = false,
        explicitWrong: Boolean = false,
        hasNext: Boolean = false,
        hasTick: Boolean = false,
        selfEvalVisible: Boolean = false,
        weakResultVisible: Boolean = false
    ) = AnswerJudge.Signals(
        word = word,
        hasOptions = hasOptions,
        selectedRows = selectedRows,
        explicitCorrect = explicitCorrect,
        explicitWrong = explicitWrong,
        hasNext = hasNext,
        hasTick = hasTick,
        selfEvalVisible = selfEvalVisible,
        weakResultVisible = weakResultVisible,
        now = 1_000L
    )

    @Test
    fun wrongChoice_twoSelectedRows_recordsOnce() {
        var state = AnswerJudge.State()
        val first = AnswerJudge.evaluate(state, signals(selectedRows = 2))
        assertTrue(first.second is AnswerJudge.Decision.Record)
        assertEquals(
            AnswerJudge.REASON_WRONG_CHOICE,
            (first.second as AnswerJudge.Decision.Record).reason
        )

        state = first.first
        val second = AnswerJudge.evaluate(state, signals(selectedRows = 2))
        assertEquals(AnswerJudge.Decision.None, second.second)
    }

    @Test
    fun explicitCorrect_vetoesStaleTwoRows() {
        val result = AnswerJudge.evaluate(
            AnswerJudge.State(),
            signals(selectedRows = 2, explicitCorrect = true)
        )

        assertEquals(AnswerJudge.Decision.None, result.second)
        assertTrue(result.first.correct)
        assertFalse(result.first.wrongRecorded)
    }

    @Test
    fun correctChoice_followingDetailIsNotWeak() {
        val option = AnswerJudge.evaluate(
            AnswerJudge.State(),
            signals(selectedRows = 1)
        )
        assertTrue(option.first.correct)

        val detail = AnswerJudge.evaluate(
            option.first,
            signals(hasOptions = false, hasNext = true)
        )
        assertEquals(AnswerJudge.Decision.None, detail.second)
    }

    @Test
    fun ordinaryDetailWithoutSelfEval_doesNotRecordWeak() {
        val result = AnswerJudge.evaluate(
            AnswerJudge.State(word = "ratio"),
            signals(hasOptions = false, hasNext = true)
        )

        assertEquals(AnswerJudge.Decision.None, result.second)
        assertFalse(result.first.weakRecorded)
    }

    @Test
    fun selfEvalFlow_followingSameWordDetail_recordsWeakOnce() {
        val question = AnswerJudge.evaluate(
            AnswerJudge.State(),
            signals(
                hasOptions = false,
                hasNext = false,
                selfEvalVisible = true
            )
        )
        assertTrue(question.first.selfEvalSeen)

        val detail = AnswerJudge.evaluate(
            question.first,
            signals(hasOptions = false, hasNext = true)
        )
        assertTrue(detail.second is AnswerJudge.Decision.Record)
        assertEquals(
            AnswerJudge.REASON_WEAK_RECALL,
            (detail.second as AnswerJudge.Decision.Record).reason
        )

        val again = AnswerJudge.evaluate(
            detail.first,
            signals(hasOptions = false, hasNext = true)
        )
        assertEquals(AnswerJudge.Decision.None, again.second)
    }

    @Test
    fun tickOnDetail_suppressesSelfEvalWeakInference() {
        val question = AnswerJudge.evaluate(
            AnswerJudge.State(),
            signals(hasOptions = false, selfEvalVisible = true)
        )
        val detail = AnswerJudge.evaluate(
            question.first,
            signals(hasOptions = false, hasNext = true, hasTick = true)
        )

        assertEquals(AnswerJudge.Decision.None, detail.second)
    }

    @Test
    fun newWord_resetsPreviousCorrectAndLocks() {
        val old = AnswerJudge.State(
            word = "ratio",
            correct = true,
            wrongRecorded = true,
            weakRecorded = true,
            selfEvalSeen = true
        )

        val next = AnswerJudge.evaluate(
            old,
            signals(word = "motivate", selectedRows = 1)
        )

        assertEquals("motivate", next.first.word)
        assertFalse(next.first.wrongRecorded)
        assertFalse(next.first.weakRecorded)
        assertFalse(next.first.selfEvalSeen)
        assertTrue(next.first.correct)
    }

    @Test
    fun blankWord_keepsPreviousStateDuringTransition() {
        val old = AnswerJudge.State(word = "ratio", correct = true)
        val result = AnswerJudge.evaluate(old, signals(word = ""))

        assertEquals("ratio", result.first.word)
        assertTrue(result.first.correct)
    }

    @Test
    fun viewAnswer_afterCorrect_isIgnored() {
        val state = AnswerJudge.State(word = "ratio", correct = true)

        assertFalse(AnswerJudge.shouldRecordViewAnswer(state, "ratio"))
        assertTrue(AnswerJudge.shouldRecordViewAnswer(AnswerJudge.State(), "ratio"))
    }

    @Test
    fun weakClick_marksCurrentWordAndLocksDetail() {
        val state = AnswerJudge.onWeakClick(AnswerJudge.State(), "ratio", 1L)

        assertTrue(state.selfEvalSeen)
        assertTrue(state.weakRecorded)

        val detail = AnswerJudge.evaluate(
            state,
            signals(hasOptions = false, hasNext = true)
        )
        assertEquals(AnswerJudge.Decision.None, detail.second)
    }
}
