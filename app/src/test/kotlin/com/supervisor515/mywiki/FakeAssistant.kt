package com.supervisor515.mywiki

import com.supervisor515.mywiki.core.ai.Answer
import com.supervisor515.mywiki.core.ai.Usage
import com.supervisor515.mywiki.core.tidy.Found
import com.supervisor515.mywiki.core.tidy.Looked
import com.supervisor515.mywiki.core.tidy.Prompt
import com.supervisor515.mywiki.core.tidy.Review
import com.supervisor515.mywiki.core.tidy.Shelved
import com.supervisor515.mywiki.core.tidy.Shortened
import com.supervisor515.mywiki.core.tidy.Written
import com.supervisor515.mywiki.core.tidy.WrittenDocument
import com.supervisor515.mywiki.core.tidy.WrittenSection
import com.supervisor515.mywiki.core.wiki.InfoRow
import com.supervisor515.mywiki.tidy.Assistant
import com.supervisor515.mywiki.tidy.AssistantProblem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json

/** 정해 둔 답을 돌려주는 AI. [answer]가 예외를 던지면 통신이 실패한 것이다. */
class FakeAssistant(
    override var connected: Boolean = true,
    var answer: (Prompt) -> Any = { if (it.name == "review") Review() else BROTH },
) : Assistant {
    val asked = ArrayList<String>()

    /** 채워질 때까지 답을 미룬다. */
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun model(): String =
        if (connected) "fake" else throw AssistantProblem(Problem(ProblemKind.SIGN_IN_AGAIN, "signed_out"))

    override suspend fun ask(model: String, prompt: Prompt): Answer {
        synchronized(asked) { asked += prompt.name }
        gate?.await()
        val text = when (val answer = answer(prompt)) {
            is Answer -> return answer
            is Shelved -> Json.encodeToString(Shelved.serializer(), answer)
            is Written -> Json.encodeToString(Written.serializer(), answer)
            is Review -> Json.encodeToString(Review.serializer(), answer)
            is Looked -> Json.encodeToString(Looked.serializer(), answer)
            is Found -> Json.encodeToString(Found.serializer(), answer)
            is Shortened -> Json.encodeToString(Shortened.serializer(), answer)
            else -> answer.toString()
        }
        return Answer(text, Usage(100, 0, 50, 0))
    }

    companion object {
        const val MEMO = "김치찌개 또 끓임. 쌀뜨물 500ml 넣으니까 국물 진해짐. 역시 돼지고기"

        /** 예시 위키에서 [MEMO]는 13번 메모가 된다. */
        val BROTH = Written(
            listOf(
                WrittenDocument(
                    "김치찌개", "국물 이야기 추가", aliases = listOf("김치 찌개"), info = listOf(InfoRow("조리 횟수", "3회")),
                    sections = listOf(
                        WrittenSection(after = "2", level = 3, heading = "국물", text = "[[쌀뜨물]] 500ml를 넣었더니 국물이 진해졌다.[^13] ~~버리려던 물의 화려한 복귀~~ 역시 돼지고기가 낫다고 느꼈다.[^13]"),
                    ),
                ),
                WrittenDocument(
                    "쌀뜨물", "문서를 새로 만듦", parent = "김치찌개",
                    sections = listOf(WrittenSection(heading = "개요", text = "[[김치찌개]]에 넣으면 국물이 진해진다.[^13]")),
                ),
            ),
        )

        fun problem(kind: ProblemKind): Nothing = throw AssistantProblem(Problem(kind, "code_1"))
    }
}
