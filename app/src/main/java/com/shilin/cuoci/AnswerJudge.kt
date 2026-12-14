package com.shilin.cuoci

/**
 * 答题结果判定的纯逻辑状态机（v3.43）。
 *
 * 旧实现主要依赖“选中行数”和“释义页是否出现下一词按钮”，在以下时机会误记：
 *  - 答对动画/RecyclerView 复用导致树上短暂残留两个 selected 行；
 *  - 选择题答对后的释义页没有稳定读到 tv_word，correctWord 对不上；
 *  - 其它题型的详情页也有“下一词”，被误当成自评题点了“模糊/忘记”；
 *  - 答对后再打开答案解析，“看答案”按钮被当成主动放弃。
 *
 * 这里把“当前单词、是否已明确答对/答错、是否经历自评题、本次是否已落库”放在一起，
 * Service 只负责从无障碍树提取信号和调用 WordStore，便于单元测试覆盖。
 */
object AnswerJudge {

    const val REASON_WRONG_CHOICE = "选择题·选错"
    const val REASON_WEAK_RECALL = "没记住"
    const val REASON_VIEW_ANSWER = "选择题·看答案"

    /** 一帧无障碍树中与答题判定有关的信号。 */
    data class Signals(
        val word: String,
        val hasOptions: Boolean,
        val selectedRows: Int,
        val explicitCorrect: Boolean,
        val explicitWrong: Boolean,
        val hasNext: Boolean,
        val hasTick: Boolean,
        /** 当前帧是否是“认识 / 模糊 / 忘记了”自评题界面。 */
        val selfEvalVisible: Boolean,
        /** 当前帧是否能明确看到“模糊 / 忘记 / 不认识”等弱记忆结果态。 */
        val weakResultVisible: Boolean,
        val now: Long
    )

    /** 同一个单词在一次答题流程中的判定状态。 */
    data class State(
        val word: String = "",
        val correct: Boolean = false,
        val wrongRecorded: Boolean = false,
        val weakRecorded: Boolean = false,
        val selfEvalSeen: Boolean = false,
        val selfEvalAt: Long = 0L,
        val updatedAt: Long = 0L
    ) {
        fun isCorrectFor(w: String): Boolean =
            correct && word.isNotBlank() && word.equals(w.trim(), ignoreCase = true)
    }

    sealed class Decision {
        object None : Decision()
        data class Record(val word: String, val reason: String) : Decision()
    }

    /**
     * 根据新一轮轮询信号推进状态。
     *
     * 注意：[Signals.word] 为空时不能清空状态——页面切换的瞬间 tv_word 经常读空，
     * 清空后反而会让随后出现的释义页失去 correctWord 保护。
     */
    fun evaluate(previous: State, signals: Signals): Pair<State, Decision> {
        val rawWord = signals.word.trim()
        if (rawWord.isEmpty()) {
            return previous.copy(updatedAt = signals.now) to Decision.None
        }

        var state = if (previous.word.isEmpty() ||
            !previous.word.equals(rawWord, ignoreCase = true)
        ) {
            // 换到新词：上一题的选中行、correctWord、落库锁全部不能带过来。
            State(word = rawWord, updatedAt = signals.now)
        } else {
            previous.copy(word = rawWord, updatedAt = signals.now)
        }

        if (signals.selfEvalVisible) {
            state = state.copy(
                selfEvalSeen = true,
                selfEvalAt = if (state.selfEvalAt == 0L) signals.now else state.selfEvalAt
            )
        }

        // 1) 选择题结果区。明确文案的优先级高于选中行数，避免动画/复用节点造成误判。
        if (signals.hasOptions) {
            val wrongByRows = !signals.explicitCorrect && signals.selectedRows >= 2
            val wrong = !signals.explicitCorrect &&
                (signals.explicitWrong || wrongByRows)
            val correct = signals.explicitCorrect ||
                (!signals.explicitWrong && signals.selectedRows == 1)

            return if (wrong && !state.wrongRecorded) {
                state = state.copy(correct = false, wrongRecorded = true)
                state to Decision.Record(rawWord, REASON_WRONG_CHOICE)
            } else {
                if (correct) state = state.copy(correct = true)
                state to Decision.None
            }
        }

        // 2) 释义/详情页。只有两种情况允许记“没记住”：
        //    a. 明确看到弱记忆结果；
        //    b. 上一屏确实是自评三按钮题，并且没有任何答对/绿勾/已记错信号。
        if (signals.hasNext) {
            val suppressWeak = signals.explicitCorrect ||
                signals.hasTick ||
                state.correct ||
                state.wrongRecorded ||
                state.weakRecorded

            val weakBySelfEvalFlow = state.selfEvalSeen &&
                !state.correct &&
                !state.wrongRecorded

            val shouldRecordWeak = !suppressWeak &&
                !state.weakRecorded &&
                (signals.weakResultVisible || weakBySelfEvalFlow)

            return if (shouldRecordWeak) {
                state = state.copy(weakRecorded = true)
                state to Decision.Record(rawWord, REASON_WEAK_RECALL)
            } else {
                state to Decision.None
            }
        }

        return state to Decision.None
    }

    /** 用户主动点“模糊 / 忘记 / 不认识”时，直接把本题标记为弱记忆，避免详情页重复推断。 */
    fun onWeakClick(previous: State, word: String, now: Long): State {
        val w = word.trim()
        if (w.isEmpty()) return previous
        val base = if (previous.word.equals(w, ignoreCase = true)) {
            previous
        } else {
            State(word = w)
        }
        return base.copy(
            selfEvalSeen = true,
            selfEvalAt = if (base.selfEvalAt == 0L) now else base.selfEvalAt,
            weakRecorded = true,
            updatedAt = now
        )
    }

    /** 答对之后再看答案/解析，不应按“看答案放弃”记录。 */
    fun shouldRecordViewAnswer(previous: State, word: String): Boolean {
        val w = word.trim()
        return w.isNotEmpty() && !previous.isCorrectFor(w)
    }
}
