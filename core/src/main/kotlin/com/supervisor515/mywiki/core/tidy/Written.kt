package com.supervisor515.mywiki.core.tidy

import com.supervisor515.mywiki.core.github.Want
import com.supervisor515.mywiki.core.wiki.InfoRow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 찾기 단계의 답 */
@Serializable
data class Found(
    /** 메모가 들어갈 문서 */
    val home: String,
    /** 함께 고칠 만한, 이미 있는 문서 */
    val related: List<String> = emptyList(),
    /** 맞춤법만 고친 메모 */
    val corrected: String = "",
)

/** 쓰기 단계의 답. 문서 전체가 아니라 바뀐 단락만 담는다. */
@Serializable
data class Written(
    val documents: List<WrittenDocument> = emptyList(),
    val newCategories: List<NewCategory> = emptyList(),
    /** 메모의 숫자로 계산해서 쓴 값들. 코드가 다시 계산해 본다. */
    val sums: List<Sum> = emptyList(),
    /** 쓰기 전에 더 읽어야 하는 단락 */
    val needs: List<Need> = emptyList(),
    /** 메모에서 위키의 내용을 지우거나 고치라고 한 말. 메모에 적힌 글자 그대로다. */
    val asked: List<String> = emptyList(),
) {
    @Serializable data class Need(val title: String, val at: String)
}

/** @property formula "12000 + 8500"처럼 메모의 숫자로 쓴 식 */
@Serializable
data class Sum(val number: String, val formula: String)

/** 통째로 올린 문서를 어디에 꽂을지 */
@Serializable
data class Shelved(
    val title: String = "",
    val categories: List<String> = emptyList(),
    val parent: String? = null,
    val aliases: List<String> = emptyList(),
    val newCategories: List<NewCategory> = emptyList(),
)

/** 웹에서 찾은 글. 글 안의 [^이름]이 [sources]를 가리킨다. */
@Serializable
data class Research(val text: String, val sources: List<Source>) {
    @Serializable data class Source(val name: String, val title: String, val url: String)
}

@Serializable
data class NewCategory(val name: String, val parent: String? = null, val description: String = "")

@Serializable
data class WrittenDocument(
    val title: String,
    /** 역사에 남길 편집 요약 */
    val summary: String,
    val categories: List<String> = emptyList(),
    val parent: String? = null,
    /** 이 문서로 넘겨줄 다른 이름 */
    val aliases: List<String> = emptyList(),
    /** 정보상자 전체 */
    val info: List<InfoRow> = emptyList(),
    /** 참이면 [sections]가 문서 전체다. 거짓이면 바뀐 단락만 있다. */
    val rewrite: Boolean = false,
    val sections: List<WrittenSection> = emptyList(),
)

/**
 * @property at 바꿀 단락 번호. null이면 새 단락
 * @property after 새 단락을 넣을 자리의 앞 단락 번호. null이면 맨 뒤
 * @property old [at] 단락에서 [text]로 바꿀 글. 문서에 있는 그대로다. null이면 단락 전체를 바꾼다.
 */
@Serializable
data class WrittenSection(
    val at: String? = null,
    val after: String? = null,
    val level: Int = 2,
    val heading: String,
    val text: String,
    val old: String? = null,
)

/** 코드를 더 볼지 물었을 때의 답 */
@Serializable
data class Looked(val notes: List<Note> = emptyList(), val requests: List<Want> = emptyList()) {
    /** @property commit 이 일을 한 커밋. 여럿에 걸치면 비운다. */
    @Serializable
    data class Note(val commit: String = "", val text: String)
}

/** 검수 단계의 답 */
@Serializable
data class Review(val problems: List<Problem> = emptyList()) {
    @Serializable
    data class Problem(val sentence: String, val why: String)
}

@Serializable
data class Shortened(val text: String)

internal val lenient = Json { ignoreUnknownKeys = true }

/** 형식을 강제하지 못한 답은 앞뒤에 다른 글이 붙을 수 있다. */
internal inline fun <reified T> parseAnswer(text: String): T? {
    val from = text.indexOf('{')
    val to = text.lastIndexOf('}')
    if (from < 0 || to < from) return null
    return try {
        lenient.decodeFromString<T>(text.substring(from, to + 1))
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** 강제할 답의 형식. 모든 칸이 꼭 있어야 하므로, 비울 수 있는 칸은 null을 허락한다. */
internal object Schema {
    private val text = type("string")
    private val maybe = buildJsonObject { put("type", JsonArray(listOf("string", "null").map(::JsonPrimitive))) }

    private fun type(name: String) = buildJsonObject { put("type", name) }
    private fun list(of: JsonObject) = buildJsonObject {
        put("type", "array")
        put("items", of)
    }

    private fun record(vararg fields: Pair<String, JsonObject>) = buildJsonObject {
        put("type", "object")
        put("properties", JsonObject(fields.toMap()))
        put("required", JsonArray(fields.map { JsonPrimitive(it.first) }))
        put("additionalProperties", false)
    }

    private val newCategories = list(record("name" to text, "parent" to maybe, "description" to text))
    val found = record("home" to text, "related" to list(text), "corrected" to text)
    /** 문서 하나를 통째로 다시 짤 때의 답 */
    val organized = written(emptyArray(), emptyArray())

    /** 바뀐 곳만 고칠 때의 답 */
    val written = written(arrayOf("old" to maybe), arrayOf("needs" to list(record("title" to text, "at" to text)), "asked" to list(text)))

    private fun written(part: Array<Pair<String, JsonObject>>, more: Array<Pair<String, JsonObject>>) = record(
        "documents" to list(
            record(
                "title" to text,
                "summary" to text,
                "categories" to list(text),
                "parent" to maybe,
                "aliases" to list(text),
                "info" to list(record("name" to text, "value" to text)),
                "rewrite" to type("boolean"),
                "sections" to list(
                    record("at" to maybe, "after" to maybe, "level" to type("integer"), "heading" to text, *part, "text" to text),
                ),
            ),
        ),
        "newCategories" to newCategories,
        "sums" to list(record("number" to text, "formula" to text)),
        *more,
    )
    val shelved = record("title" to text, "categories" to list(text), "parent" to maybe, "aliases" to list(text), "newCategories" to newCategories)
    val review = record("problems" to list(record("sentence" to text, "why" to text)))
    val looked = record("notes" to list(record("commit" to text, "text" to text)), "requests" to list(record("kind" to text, "ref" to text, "path" to text)))
    val shortened = record("text" to text)
    val untangled = record("fixes" to list(record("id" to type("integer"), "action" to text, "text" to text)))
}
