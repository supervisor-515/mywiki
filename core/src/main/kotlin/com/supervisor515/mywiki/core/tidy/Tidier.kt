package com.supervisor515.mywiki.core.tidy

import com.supervisor515.mywiki.core.ai.Answer
import com.supervisor515.mywiki.core.github.LOOKED
import com.supervisor515.mywiki.core.github.Looker
import com.supervisor515.mywiki.core.github.Want
import com.supervisor515.mywiki.core.github.commitRepo
import com.supervisor515.mywiki.core.github.commitsIn
import com.supervisor515.mywiki.core.github.isThin
import com.supervisor515.mywiki.core.github.withoutSecrets
import com.supervisor515.mywiki.core.wiki.Change
import com.supervisor515.mywiki.core.wiki.Document
import com.supervisor515.mywiki.core.wiki.EditRefused
import com.supervisor515.mywiki.core.wiki.Editor
import com.supervisor515.mywiki.core.wiki.Imported
import com.supervisor515.mywiki.core.wiki.isDocument
import com.supervisor515.mywiki.core.wiki.readDocument
import com.supervisor515.mywiki.core.wiki.Memo
import com.supervisor515.mywiki.core.wiki.Undo
import com.supervisor515.mywiki.core.wiki.Wiki
import com.supervisor515.mywiki.core.wiki.asWritten
import com.supervisor515.mywiki.core.wiki.cleanTitle
import com.supervisor515.mywiki.core.wiki.isJoke
import com.supervisor515.mywiki.core.wiki.isRow
import com.supervisor515.mywiki.core.wiki.photoIn
import com.supervisor515.mywiki.core.wiki.place
import com.supervisor515.mywiki.core.wiki.plain
import com.supervisor515.mywiki.core.wiki.revise
import com.supervisor515.mywiki.core.wiki.sentences
import com.supervisor515.mywiki.core.wiki.toBody
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 이보다 작은 위키는 문서를 모두 보여 주고 찾기 단계를 건너뛴다. */
private const val SMALL_WIKI = 6_000

/** AI가 단락을 더 달라고 할 수 있는 횟수 */
private const val MAX_READS = 2

/** 문서 목록에 올릴 개수. 더 많으면 메모와 가까운 것만 올린다. */
private const val MAX_LISTED = 200

/** 코드를 볼지 묻는 횟수. 처음은 커밋 기록만 보여 주고, 두 번까지 고른 것을 보여 준다. */
private const val MAX_LOOKS = 3
private const val MAX_NOTES = 40
private const val MAX_NOTE = 500

/** 이보다 짧은 문서는 단락을 고르지 않고 모두 보여 준다. */
private const val SHORT = 1_500

/** 늘 함께 보여 주는 개요의 크기 */
private const val OVERVIEW_SIZE = 1_200

/** 메모에서 위키를 고치라고 시키는 말 */
private val ORDER = Regex("""지워|지우|삭제|없애|빼|고쳐|고치|바꿔|바꾸|수정|정정|정리해|옮겨|합쳐|줄여""")

class TidyFailed(message: String) : Exception(message)

/**
 * 메모를 정리한다. 통신과 저장은 바깥에 맡기고, 여기서는 순서와 규칙만 다룬다.
 * @param looker 커밋 글만으로 모자랄 때 코드를 보는 길
 * @param ask AI에게 묻는다. 실패하면 예외를 던지고, 다음에 [TidyProgress]부터 이어서 한다.
 */
class Tidier(private val zone: ZoneId, private val looker: Looker? = null, private val ask: suspend (Prompt) -> Answer) {

    /**
     * @param save 한 단계가 끝날 때마다 불린다.
     * @return 저장할 변경. 저장하기 전에 [stale]로 그 사이 문서가 바뀌지 않았는지 확인해야 한다.
     */
    suspend fun run(
        wiki: Wiki,
        task: TidyTask,
        options: TidyOptions,
        now: Long,
        from: TidyProgress = TidyProgress(),
        save: suspend (TidyProgress) -> Unit = {},
    ): Tidied {
        // 문서를 다시 짜거나 지운 뒤를 맞추는 일에는 메모가 없다.
        val memo = if (task.docId != null) Memo(task.memoId, now, "") else wiki.memoById.getValue(task.memoId)
        val run = Run(wiki, memo, task, options, now, from, save)
        if (task.docId == null && task.wrong == null && !task.research && !task.request && !task.edit && commitRepo(memo.text) == null && isDocument(memo.text)) return run.shelve()
        if (task.organize) return run.organize()
        return if (commitRepo(memo.text) == null && (task.mode == TidyMode.RAW || task.mode == TidyMode.SPELL)) run.placeAsWritten() else run.rewrite()
    }

    private inner class Run(
        val wiki: Wiki, private val first: Memo, val task: TidyTask, val options: TidyOptions, val now: Long,
        var progress: TidyProgress, val save: suspend (TidyProgress) -> Unit,
    ) {
        /** 코드에서 확인한 것도 근거로 남도록 커밋 기록에 이어 적는다. */
        val memo get() = if (progress.notes.isEmpty()) first else first.copy(text = first.text + "\n\n$LOOKED\n" + progress.notes.joinToString("\n") { "- $it" })

        suspend fun update(next: TidyProgress) {
            progress = next
            save(next)
        }

        /** 다시 짤 문서 */
        private val organized = task.docId?.takeIf { task.organize }?.let(wiki.byId::get)?.takeUnless { it.gone || it.locked }

        /** 앱이 모아 온 커밋이다. 간추려 쓰는 것이 맞으므로 빠진 숫자를 따지지 않고, 로그를 문서에 그대로 붙이지도 않는다. */
        private val commits = task.wrong == null && commitRepo(first.text) != null

        /** 사용자가 쓴 보통 메모다. 메모에서 위키를 고치라고 시킨 말은 따른다. */
        private val plainMemo = task.docId == null && task.wrong == null && !task.request && !task.edit && !task.research && !commits

        private val today: LocalDate = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()

        suspend fun answer(prompt: Prompt): Answer = ask(prompt).also {
            progress = progress.copy(calls = progress.calls + 1, tokens = progress.tokens + (it.usage?.total ?: 0))
        }

        suspend fun send(prompt: Prompt): String = answer(prompt).text

        /** 완성된 문서를 올린 것이면 글은 그대로 두고 제목, 분류, 상위 문서, 다른 이름만 정한다. */
        suspend fun shelve(): Tidied {
            val whole = readDocument(memo.text, memo.id)
            val fixed = task.target ?: whole.alias?.let(wiki::find)?.title ?: whole.title
            if (task.mode == TidyMode.RAW && fixed != null) return putAsWritten(fixed, memo.text)
            val listed = if (wiki.documents.size <= MAX_LISTED) wiki.documents else wiki.near((whole.title ?: "") + "\n" + whole.body.take(3_000), MAX_LISTED)
            val shelf = parseAnswer<Shelved>(send(Prompts.shelve(wiki, whole, listed, zone))) ?: throw TidyFailed("shelve_format")
            val title = cleanTitle(fixed ?: shelf.title).ifEmpty { titleOf(memo) }
            val doc = WrittenDocument(
                title, if (wiki.find(title) == null) "올린 문서를 옮김" else "올린 글을 옮김", shelf.categories, whole.parent?.takeIf { wiki.find(it) != null } ?: shelf.parent,
                listOfNotNull(whole.alias) + shelf.aliases,
            )
            val assembly = assemble(Written(listOf(doc), shelf.newCategories), wiki.byId.keys, whole)
            assembly.problems.firstOrNull()?.let { throw TidyFailed(it) }
            return finish(assembly)
        }

        fun report(assembly: Assembly?) = TidyReport(
            items = assembly?.edited.orEmpty().map { TidyReport.Item(it.after.id, it.after.rev, it.before == null) },
            redirects = assembly?.change?.redirects.orEmpty().filterValues { it != null }.keys.toList(),
            skipped = assembly?.skipped.orEmpty(),
            undo = assembly?.change?.undo ?: Undo(emptyMap()),
            looked = progress.looks > 0, read = progress.focus.orEmpty().values.sumOf { it.size }, prompt = PROMPT_VERSION, calls = progress.calls, tokens = progress.tokens,
        )

        /** 문장은 건드리지 않고 넣을 자리만 찾는다. */
        suspend fun placeAsWritten(): Tidied {
            val fixed = task.target?.let(::cleanTitle)?.ifEmpty { null }
            if (fixed != null && task.mode == TidyMode.RAW) return putAsWritten(fixed, memo.text)
            val found = find()
            val home = fixed ?: found.home
            val text = found.corrected.takeIf { task.mode == TidyMode.SPELL && sameWords(memo.text, it) } ?: memo.text
            return putAsWritten(home, text).let {
                val failed = task.mode == TidyMode.SPELL && text === memo.text && found.corrected != memo.text
                Tidied(it.change, it.report.copy(asWritten = failed))
            }
        }

        fun putAsWritten(wanted: String, text: String): Tidied {
            var title = cleanTitle(wanted).ifEmpty {
                wiki.documents.map { it.title }.filter { it.length >= 2 && it in memo.text }.maxByOrNull { it.length } ?: titleOf(memo)
            }
            // 고칠 수 없는 문서면 옆에 새 문서를 만들지 않고 메모로 남겨 둔다.
            if (wiki.find(title)?.locked == true) {
                return Tidied(Change(), report(null).copy(skipped = listOf(wiki.find(title)!!.title)))
            }
            title = wiki.find(title)?.title ?: title
            val change = wiki.place(memo.copy(text = text), title, now, Editor.AI)
            val doc = change.documents.single()
            val kept = change.copy(memos = listOf(memo.copy(waiting = false)))
            return Tidied(
                kept,
                report(null).copy(items = listOf(TidyReport.Item(doc.id, doc.rev, wiki.find(title) == null)), undo = kept.undo!!),
            )
        }

        suspend fun find(): Found {
            val listed = if (wiki.documents.size <= MAX_LISTED) wiki.documents else wiki.near(memo.text, MAX_LISTED)
            return parseAnswer<Found>(send(Prompts.find(wiki, memo, listed, options, zone))) ?: throw TidyFailed("find_format")
        }

        suspend fun rewrite(): Tidied {
            if (progress.step == TidyStep.FIND) update(choose().let { if (lookable()) it.copy(step = TidyStep.LOOK) else it })
            if (progress.step == TidyStep.LOOK) {
                look()
                // 이미 정리한 커밋을 다시 보았는데 새로 안 것이 없으면 문서를 건드릴 까닭이 없다.
                if (progress.notes.isEmpty() && wiki.documents.any { first.id in it.memoIds }) return Tidied(Change(), report(null))
                update(progress.copy(step = TidyStep.WRITE))
            }
            // 이어서 하는 사이에 문서가 바뀌었으면 쓴 것을 버리고 다시 쓴다.
            if (progress.focus == null || touched()) {
                val found = aim(progress.documents.mapNotNull(wiki::find).distinctBy { it.id })
                if (task.wrong != null) progress = progress.copy(documents = progress.documents.filter { wiki.find(it)?.id in found })
                val base = progress.documents.mapNotNull(wiki::find).associate { it.id to it.rev }
                update(progress.copy(step = TidyStep.WRITE, written = null, rewritten = false, focus = found, reads = 0, base = base, reviewed = false))
            } else if (stale(wiki, progress)) {
                // 사용자가 같은 문서의 다른 곳을 고쳤을 뿐이면 이미 받은 답을 그대로 쓴다.
                update(progress.copy(base = progress.base.mapValues { (id, _) -> wiki.byId.getValue(id).rev }))
            }
            if (task.edit && progress.focus!!.isEmpty()) return Tidied(Change(), report(null))
            val documents = progress.documents.mapNotNull(wiki::find).distinctBy { it.id }
            if (task.wrong != null && documents.isEmpty()) return Tidied(Change(), report(null))
            val research = progress.research
            fun prompt() = Prompts.write(
                wiki, memo, documents, progress.home, task, options, zone, research, focus = progress.focus, last = progress.reads >= MAX_READS,
            )
            val base = progress.base
            var raw = ""
            var written = progress.written
            if (written == null) {
                while (true) {
                    raw = send(prompt())
                    written = parseAnswer(raw)
                    // 보여 준 단락으로 모자라면 AI가 고른 단락만 더 보여 준다.
                    val focus = written?.let { progress.focus!!.open(needs(it, documents)) }
                    if (focus == null || focus == progress.focus || progress.reads >= MAX_READS) break
                    update(progress.copy(focus = focus, reads = progress.reads + 1))
                }
                update(progress.copy(step = TidyStep.REVIEW, written = written, base = base, marks = marks()))
            }
            val known = citedIn(documents) + (memo.id to memo)
            fun evidence(sums: List<Sum>) = Evidence(known, zone, research, sums, task.wrong?.let(::refsIn)?.toSet(), documents, memo, task.removed)
            while (true) {
                val answer = written
                val ordered = answer != null && ordered(answer)
                val assembly = answer?.let { assemble(it, base.keys) }
                val evidence = evidence(answer?.sums.orEmpty())
                val wrong = when {
                    assembly == null -> listOf("답을 정해진 형식으로 읽을 수 없다.")
                    else -> assembly.problems + evidence.wrongSums + assembly.edited.flatMap { it.check(evidence, sourced = !task.request, whole = !task.request && !ordered) } +
                        if (plainMemo && !ordered && assembly.skipped.isEmpty()) missingFrom(memo, assembly.edited) else emptyList()
                }
                val doubts = if (wrong.isEmpty()) reviewed(assembly!!, answer) else emptyList()
                val problems = wrong + doubts.map { "“${plain(it.sentence).trim()}”: ${it.why}" }
                if (problems.isEmpty()) return finish(assembly!!)
                if (progress.rewritten) return salvage(answer ?: Written(), ::evidence, base.keys, problems, doubts, ordered)
                raw = send(Prompts.rewrite(prompt(), raw.ifEmpty { lenient.encodeToString(Written.serializer(), written ?: Written()) }, problems))
                written = parseAnswer(raw)
                update(progress.copy(written = written, rewritten = true))
            }
        }

        /** 메모에서 위키의 내용을 지우거나 고치라고 했고, 답이 그 말을 정확히 옮겼는지 */
        fun ordered(answer: Written): Boolean {
            fun flat(text: String) = text.filterNot(Char::isWhitespace)
            return plainMemo && answer.asked.any { flat(it).length >= 2 && flat(it) in flat(memo.text) && ORDER.containsMatchIn(it) }
        }

        /** 보여 준 단락이 그 사이 바뀌었는지 */
        fun touched() = progress.base.keys.any { id -> wiki.byId[id]?.takeUnless { it.gone }?.mark(progress.focus?.get(id).orEmpty()) != progress.marks[id] }

        fun marks() = progress.base.keys.mapNotNull { id -> wiki.byId[id]?.let { id to it.mark(progress.focus?.get(id).orEmpty()) } }.toMap()

        suspend fun lookable() = commits && isThin(first.text) && looker?.allowed(commitRepo(first.text)!!) == true

        /** 커밋 기록을 먼저 읽히고, 모자라면 AI가 고른 코드를 가져다 보여 준다. 끊기면 고른 것부터 다시 가져온다. */
        suspend fun look() {
            val repo = commitRepo(first.text)!!
            val shas = commitsIn(first.text)
            val doc = progress.documents.firstOrNull()?.let(wiki::find)
            val asked = HashSet<Want>()
            while (progress.looks == 0 || progress.looks < MAX_LOOKS && progress.wants.isNotEmpty()) {
                val shown = progress.wants.takeIf { it.isNotEmpty() }?.let { looker!!.look(repo, it) }
                asked += progress.wants
                val answer = parseAnswer<Looked>(send(Prompts.look(wiki, first.text, doc, progress.notes, shown, last = progress.looks == MAX_LOOKS - 1))) ?: Looked()
                // 보여 준 적 없는 숫자나 커밋이 든 말은 근거로 삼지 않는다.
                val seen = digits(first.text + "\n" + shown.orEmpty())
                val notes = if (shown == null) emptyList() else answer.notes.mapNotNull { note ->
                    val text = withoutSecrets(note.text).replace(Regex("""\s+"""), " ").trim().take(MAX_NOTE)
                    val sha = note.commit.take(7).takeIf { it in shas }
                    if (text.isEmpty() || (digits(text) - seen).any { n -> n.toDoubleOrNull()?.let { it > 10 } != false }) null else listOfNotNull(sha, text).joinToString(" ")
                }
                val wants = answer.requests.filter { it !in asked && (it.kind != "commit" || it.ref.take(7) in shas) }.distinct().take(MAX_WANTS)
                update(progress.copy(looks = progress.looks + 1, wants = wants, notes = (progress.notes + notes).distinct().take(MAX_NOTES)))
            }
        }

        /**
         * 두 번 써도 걸리면, 걸리는 곳만 빼고 나머지는 살린다.
         * 보통 메모에서 옮기지 못한 것이 있으면 메모를 쓴 그대로 덧붙여 잃지 않는다.
         */
        fun salvage(
            answer: Written, evidence: (List<Sum>) -> Evidence, shown: Set<Long>, problems: List<String>, doubts: List<Review.Problem>, ordered: Boolean,
        ): Tidied {
            val sums = answer.sums.filter { evidence(listOf(it)).wrongSums.isEmpty() }
            val proof = evidence(sums)
            fun build(documents: List<WrittenDocument>, raw: String? = null) = assemble(answer.copy(documents = documents, sums = sums), shown, salvaging = true, raw = raw)
            fun sound(documents: List<WrittenDocument>) = build(documents).let { made ->
                made.problems.isEmpty() && made.edited.all { it.check(proof, sourced = !task.request, whole = !task.request && !ordered).isEmpty() }
            }
            // 검수에서 짚은 문장을 썼거나 지운 단락은 숫자가 맞아도 믿지 않는다.
            val suspects = doubts.map { plain(it.sentence).trim().take(40) }.filter { it.length >= 2 }
            fun blamed(doc: WrittenDocument, part: WrittenSection): Boolean {
                val text = plain(part.text)
                val old = wiki.find(cleanTitle(doc.title))?.sections
                val was = plain(part.old ?: part.at?.let { old?.at(it) }?.let { old?.getOrNull(it) }?.text.orEmpty())
                return suspects.any { it in text || it in was } || text.lines().any { line -> line.trim().length >= 8 && problems.any { line.trim() in it } }
            }
            val mark = "[^${memo.id}]"
            var dropped = false
            val kept = answer.documents.fold(emptyList<WrittenDocument>()) { done, doc ->
                val old = wiki.find(cleanTitle(doc.title))
                // 문서 전체를 다시 쓴 답은 일부만 받으면 나머지를 잃는다.
                if (doc.rewrite && old != null) {
                    if (doc.sections.none { blamed(doc, it) } && sound(done + doc)) done + doc else done
                } else {
                    val bare = doc.copy(info = if (old == null || sound(done + doc.copy(sections = emptyList()))) doc.info else old.content.info, sections = emptyList())
                    val sections = doc.sections.fold(bare) { now, part ->
                        now.copy(sections = now.sections + part).takeIf { !blamed(doc, part) && sound(done + it) } ?: now.also { if (mark in part.text) dropped = true }
                    }
                    if (sections.sections.isEmpty()) done else done + sections
                }
            }
            val made = kept.takeIf { it.isNotEmpty() }?.let(::build)
            fun Assembly.report() = finish(this).let { Tidied(it.change, it.report.copy(problems = problems)) }
            if (!plainMemo || ordered) return made?.report() ?: Tidied(Change(), report(null).copy(problems = problems))
            val home = task.target ?: answer.documents.firstOrNull { wiki.find(cleanTitle(it.title))?.locked != true }?.title ?: progress.home
            if (made != null && made.edited.isNotEmpty()) {
                val now = made.edited.joinToString("\n") { edit -> edit.after.content.body.lineSequence().joinToString("\n") { plain(it) } }
                val told = plain(memo.text)
                val lost = dropped || made.edited.none { memo.id in it.after.memoIds } || missingFrom(memo, made.edited).isNotEmpty() || suspects.any { it !in now && it in told } ||
                    missingNumbers(memo, made.edited, zone).isNotEmpty()
                if (!lost) return made.report()
                val place = made.edited.firstOrNull { it.after.id == wiki.find(cleanTitle(home.orEmpty()))?.id }?.after?.title
                if (place != null) return build(kept, raw = place).report().let { Tidied(it.change, it.report.copy(asWritten = true)) }
            }
            return putAsWritten(home.orEmpty(), memo.text).let { Tidied(it.change, it.report.copy(asWritten = true, problems = problems)) }
        }

        /**
         * 문서 하나를 다시 짠다. AI에게는 많아야 세 번 묻는다: 쓰기, 걸린 단락만 고치기, 검수.
         * 끝까지 걸리는 단락은 원래 글로 두고 나머지는 모두 살린다.
         */
        suspend fun organize(): Tidied {
            val doc = organized ?: return Tidied(Change(), report(null))
            if (progress.step == TidyStep.FIND) update(choose())
            // 문서를 통째로 다시 보내지 않는다. 사용자가 고친 글이 먼저다.
            if (progress.written != null && stale(wiki, progress)) return Tidied(Change(), report(null).copy(problems = listOf(EDITED_MEANWHILE)))
            val known = citedIn(listOf(doc))
            val prompt = Prompts.write(wiki, memo, listOf(doc), null, task, options, zone, null, doc)
            val base = mapOf(doc.id to doc.rev)
            var written = progress.written
            if (written == null) {
                written = parseAnswer<Written>(send(prompt)) ?: throw TidyFailed("write_format")
                update(progress.copy(step = TidyStep.REVIEW, written = written, base = base))
            }
            fun Written.usable(): Written {
                val evidence = Evidence(known, zone, shown = listOf(doc))
                return copy(sums = sums.filter { Evidence(evidence.sources, zone, sums = listOf(it), shown = listOf(doc)).wrongSums.isEmpty() })
            }
            fun problemsOf(answer: Written): List<String> {
                val assembly = assemble(answer, base.keys)
                val evidence = Evidence(known, zone, sums = answer.sums, shown = listOf(doc))
                return assembly.problems + assembly.edited.flatMap { it.check(evidence, sourced = false) }
            }
            val organizer = Organizer({ wiki.find(it)?.id ?: it }, doc, ::problemsOf)
            val gone = ArrayList<WrittenSection>()
            var answer = written.usable()
            var result = organizer.salvage(answer)
            val kept = ArrayList<TidyReport.Kept>()
            fun keep(rejected: List<Rejected>) = rejected.mapTo(kept) { TidyReport.Kept(it.part.heading.trim(), it.problems.first()) }
            if (result.rejected.isNotEmpty() && !progress.rewritten) {
                val before = result.rejected
                val again = parseAnswer<Written>(send(Prompts.repair(prompt, result.rejected)))
                answer = organizer.repaired(answer, result.rejected, again).usable()
                update(progress.copy(written = answer, rewritten = true))
                gone += before.map { it.part }
                result = organizer.salvage(answer, gone)
                // 고친 답도 받지 못한 단락
                val now = answer.documents.first().sections.map { it.heading.trim() }.toSet()
                keep(before.filter { it.part.heading.trim() !in now })
            }
            keep(result.rejected)
            var assembly = assemble(result.written, base.keys)
            val notes = ArrayList<String>()
            val found = reviewed(assembly, result.written)
            if (found.isNotEmpty()) {
                val current = result.written
                val blamed = LinkedHashMap<WrittenSection, String>()
                for (problem in found) {
                    val parts = organizer.blamed(current, problem.sentence)
                    parts.forEach { blamed.putIfAbsent(it, problem.why) }
                    if (parts.isEmpty()) notes += "“${plain(problem.sentence).trim()}”: ${problem.why}"
                }
                // 정보상자는 어느 줄이 문제인지 알기 어려우므로, 짚은 말이 든 줄을 뺀다.
                val draft = current.documents.first()
                val info = draft.info.filter { row -> row in doc.content.info || found.none { plain(row.value).trim() in plain(it.sentence) } }
                if (blamed.isNotEmpty() || info != draft.info) {
                    kept += blamed.map { (part, why) -> TidyReport.Kept(part.heading.trim(), why) }
                    result = organizer.salvage(current.copy(documents = listOf(draft.copy(info = info, sections = draft.sections - blamed.keys))), gone + blamed.keys)
                    keep(result.rejected)
                    assembly = assemble(result.written, base.keys)
                }
            }
            // 여기까지 왔으면 남은 문제가 없어야 한다. 있으면 원래 글을 지킨다.
            val left = problemsOf(result.written)
            if (left.isNotEmpty()) return Tidied(Change(), report(null).copy(problems = left, kept = kept))
            return finish(assembly).let { Tidied(it.change, it.report.copy(problems = notes, kept = kept.distinctBy { k -> k.section })) }
        }

        fun finish(assembly: Assembly): Tidied {
            // 넣을 곳이 모두 고칠 수 없는 문서였으면 메모는 기다리게 둔다.
            if (assembly.edited.isEmpty() && assembly.skipped.isNotEmpty()) {
                return Tidied(Change(), report(null).copy(skipped = assembly.skipped))
            }
            // 이미 정리했던 메모라도 코드에서 확인한 것은 남긴다.
            val change = if (progress.notes.isEmpty() || assembly.edited.isEmpty()) assembly.change else assembly.change.copy(memos = listOf(memo.copy(waiting = false)))
            return Tidied(change, report(assembly))
        }

        fun assemble(written: Written, shown: Set<Long>, whole: Imported? = null, salvaging: Boolean = false, raw: String? = null) = wiki.assemble(
            memo, written, shown, now = now, today = today, whole = whole, research = progress.research,
            jokes = task.request || !task.edit && (options.tone != Tone.MILD) && task.mode != TidyMode.SERIOUS,
            target = organized?.title ?: task.target.takeIf { task.wrong == null && !(task.edit && written.documents.isEmpty()) }?.let { wiki.find(it)?.title ?: cleanTitle(it) },
            near = !task.research && !task.organize && (options.near && task.target == null || task.wrong != null),
            free = salvaging || !plainMemo && !commits || ordered(written) && written.documents.isNotEmpty(),
            organize = task.organize,
            focus = progress.focus,
            raw = raw,
        )

        suspend fun reviewed(assembly: Assembly, written: Written): List<Review.Problem> {
            if (assembly.edited.isEmpty() || progress.reviewed) return emptyList()
            val review = parseAnswer<Review>(send(Prompts.review(
                wiki, progress.focus, memo, assembly.edited, task, zone, written, progress.research,
                unused = if (plainMemo) missingNumbers(memo, assembly.edited, zone) else emptySet(), ordered = ordered(written),
            ))) ?: throw TidyFailed("review_format")
            update(progress.copy(reviewed = review.problems.isEmpty()))
            return review.problems
        }

        /** AI에게 보여 줄 문서를 고른다. */
        suspend fun choose(): TidyProgress {
            if (task.organize) return progress.copy(step = TidyStep.WRITE, documents = listOfNotNull(organized?.title))
            if (task.research) {
                val target = task.target!!
                val doc = wiki.find(target)
                val found = answer(Prompts.research(wiki, doc, target, memo.text, today))
                val research = researchFrom(found, memo.id).let { if (memo.text.trim() == fillGaps(target)) it.first(Prompts.factLimit(doc)) else it }
                if (research.sources.isEmpty()) throw TidyFailed("no_sources")
                return progress.copy(step = TidyStep.WRITE, documents = fit(listOf(target)), home = target, research = research)
            }
            val next = progress.copy(step = TidyStep.WRITE)
            if (task.wrong != null) {
                val ids = refsIn(task.wrong).toSet()
                // 바로잡은 문서에도 같은 내용이 더 있을 수 있다.
                val same = wiki.documents.filter { doc -> !doc.locked && (doc.title == task.target || doc.memoIds.any(ids::contains)) }.sortedBy { it.title != task.target }
                return next.copy(documents = same.take(MAX_DOCUMENTS).map { it.title })
            }
            // 넣을 문서가 정해져 있으면 다른 문서는 보지도 고치지도 않는다.
            task.target?.let { return next.copy(documents = fit(listOf(it))) }
            if (wiki.documents.sumOf { it.content.body.length } <= SMALL_WIKI) {
                return next.copy(documents = wiki.near(memo.text, Int.MAX_VALUE).map { it.title })
            }
            val found = find()
            val home = cleanTitle(found.home)
            // AI가 새 문서라고 해도, 이름이 비슷한 문서가 있으면 함께 보여 준다.
            val rest = found.related.take(4) + wiki.near(home + "\n" + memo.text, 2).map { it.title }
            return progress.copy(step = TidyStep.WRITE, home = home, documents = fit(listOf(home) + rest))
        }

        fun fit(titles: List<String>): List<String> = titles.mapNotNull(wiki::find).distinctBy { it.id }.take(MAX_DOCUMENTS).map { it.title }

        /** 처음에 보여 줄 단락. 첫 문서에서만 고르고 다른 문서는 목차만 보여 준다. */
        fun aim(documents: List<Document>): Focus {
            if (task.wrong != null) return documents.mapNotNull { doc ->
                val own = doc.title == task.target
                val found = doc.saying(task.wrong, memo.id, own) + if (own) doc.stale(task.wrong, memo.text, memo.id) else emptyMap()
                if (found.isEmpty() && !(own && doc.staleInfo(task.wrong, memo.text))) null else doc.id to found
            }.toMap()
            if (task.edit) return documents.associate { it.id to it.touched(memo.id) + it.stale(task.removed.orEmpty(), memo.text, memo.id) }
                .filter { (id, found) -> found.isNotEmpty() || memo.id < 0 && wiki.byId.getValue(id).staleInfo(task.removed.orEmpty(), "") }
            val query = memo.text + progress.research?.text.orEmpty()
            return documents.withIndex().associate { (i, doc) ->
                doc.id to when {
                    i > 0 -> emptyMap()
                    task.section == TidyTask.WHOLE -> doc.everything()
                    task.section != null -> emptyMap<Int, Int>().let { none -> mapOf(doc.id to none).open(listOf(doc to doc.placed(task.section))).getValue(doc.id) }
                    task.request -> doc.aim(query)
                    // 짧은 문서는 골라 보여 주고 다시 묻는 것보다 한 번에 보여 주는 편이 덜 든다.
                    doc.content.body.length <= SHORT -> doc.everything()
                    doc.overview() == null -> doc.aim(query)
                    // 개요는 새 내용으로 틀려지기 쉬워서 늘 함께 본다.
                    else -> mapOf(doc.overview()!! to OVERVIEW_SIZE) + doc.aim(query)
                }
            }
        }

        /** 사용자가 고른 단락. 그 사이 번호가 바뀌었으면 제목으로 찾는다. */
        fun Document.placed(label: String): Int = sections.indices.firstOrNull { sections[it].label() == label }
            ?: sections.indices.singleOrNull { sections[it].title == label.substringAfter(' ') } ?: throw TidyFailed("no_section")

        /** 답에서 달라고 했거나, 보지 않고 고치려고 한 단락 */
        fun needs(answer: Written, documents: List<Document>): List<Pair<Document, Int>> {
            fun spot(title: String, at: String) = documents.find { it.id == wiki.find(cleanTitle(title))?.id && !it.locked }
                ?.let { doc -> doc.sections.at(at).takeIf { it >= 0 }?.let { doc to it } }
            val blind = answer.documents.flatMap { doc ->
                doc.sections.mapNotNull { part ->
                    part.at?.let { spot(doc.title, it) }?.takeIf { (old, at) ->
                        val room = progress.focus?.get(old.id)?.get(at)
                        room == null || part.old == null && old.sections[at].text.length > room
                    }
                }
            }
            return blind + if (answer.documents.isEmpty() || blind.isNotEmpty()) answer.needs.mapNotNull { spot(it.title, it.at) } else emptyList()
        }

        /** 문서에 쓰인 메모. 숫자와 날짜를 폰에서 견주는 데만 쓰고 AI에게는 보내지 않는다. */
        fun citedIn(documents: List<Document>): Map<Long, Memo> = documents.flatMap { it.memoIds }.distinct().mapNotNull(wiki.memoById::get).associateBy { it.id }
    }

    /** 단락 하나를 짧게 줄인다. 사실을 잃었거나 줄지 않았으면 [TidyFailed] */
    suspend fun shorten(wiki: Wiki, docId: Long, section: Int, now: Long): Change {
        val doc = wiki.byId.getValue(docId)
        if (doc.locked) throw TidyFailed("locked")
        val old = doc.sections[section]
        val text = old.lines.joinToString("\n").trim('\n')
        val sources = refsIn(text).mapNotNull(wiki.memoById::get)
        val answer = parseAnswer<Shortened>(ask(Prompts.shorten(doc, text)).text)?.text ?: throw TidyFailed("shorten_format")
        val photos = old.lines.filter { photoIn(it) != null }
        val sections = doc.sections.toMutableList()
        sections[section] = old.copy(lines = answer.trim('\n').split('\n').filterNot { it.startsWith("#") || it in photos } + photos)
        val change = revise(doc, Editor.AI, "‘${old.title}’ 단락을 줄임", doc.content.copy(body = sections.toBody()), now)
        val after = change.documents.single()
        val shorter = plain(answer).length < plain(text).length
        val sound = Edited(doc, after).check(Evidence(sources.associateBy { it.id }, zone, correction = emptySet(), shown = listOf(doc))).isEmpty()
        // 농담에 든 숫자는 사라져도 된다.
        fun numbers(value: String) = digits(value.split('\n').flatMap(::sentences).filterNot(::isJoke).joinToString(" ") { plain(it) })
        if (!shorter || !sound || (numbers(text) - numbers(answer)).isNotEmpty()) throw TidyFailed("shorten_check")
        return change
    }
}

private val MD_LINK = Regex("""\(?\[[^\[\]]*\]\((https?://[^\s()]+(?:\([^\s()]*\))?[^\s()]*)\)\)?""")

private val ITEM = Regex("""^(?:[-*•]|\d+[.)]) .*""")

/** 앞의 사실 [count]개만 남긴다. 넘치는 것을 AI에게 다시 묻지 않고 잘라 낸다. */
internal fun Research.first(count: Int): Research {
    val lines = text.lines()
    val end = lines.indices.filter { ITEM.matches(lines[it]) }.getOrNull(count) ?: return this
    val kept = lines.take(end).joinToString("\n").trim()
    val used = sources.filter { "[^${it.name}]" in kept }
    return if (used.isEmpty()) this else Research(kept, used)
}

/** 검색 결과의 주소마다 이름을 붙이고, 글 속의 주소를 그 이름의 각주로 바꾼다. */
internal fun researchFrom(answer: Answer, memoId: Long): Research {
    fun clean(url: String) = url.replace(Regex("""[?&]utm_source=[^&#]*"""), "").trimEnd('/')
    val links = answer.links.filter { it.url.startsWith("http") }
    val sources = links.distinctBy { clean(it.url) }.mapIndexed { i, link -> Research.Source("웹$memoId-${i + 1}", link.title, clean(link.url)) }
    fun ref(url: String) = sources.find { it.url == clean(url) }?.let { "[^${it.name}]" }
    var text = answer.text
    // 글에 주소가 없는 출처는 알려 준 자리에 붙인다. 뒤에서부터 넣어야 자리가 밀리지 않는다.
    for (link in links.filter { it.url !in text }.sortedByDescending { it.end }) {
        val at = link.end.coerceIn(0, text.length)
        text = text.substring(0, at) + ref(link.url) + text.substring(at)
    }
    text = MD_LINK.replace(text) { match -> ref(match.groupValues[1]) ?: match.value }
    return Research(text, sources)
}

/** 문서를 다시 짜는 사이에 사용자가 직접 고쳤다. */
const val EDITED_MEANWHILE = "정리하는 사이에 직접 고친 문서라서 그대로 두었다."

/** 그 사이 근거로 삼은 문서가 바뀌었는지 */
fun stale(wiki: Wiki, progress: TidyProgress): Boolean = progress.base.any { (id, rev) -> wiki.byId[id]?.rev != rev }

/** 메모의 첫 줄로 지은 제목 */
fun titleOf(memo: Memo): String {
    val first = cleanTitle(plain(memo.text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()))
    return (if (first.length > 22) first.take(22).trim() + "…" else first).ifEmpty { "제목 없는 메모" }
}

/** 메모와 가까운 문서부터. 제목이 메모에 나오거나 드문 글자 짝이 겹칠수록 가깝다. */
internal fun Wiki.near(text: String, limit: Int): List<Document> {
    fun pairs(value: String) = value.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.length >= 2 }.flatMapTo(HashSet()) { it.windowed(2) }
    val wanted = pairs(text)
    val flat = text.lowercase().filterNot(Char::isWhitespace)
    val inDocs = documents.associateWith { doc -> doc.searchText.let { body -> wanted.filterTo(HashSet()) { it in body || it in doc.title.lowercase() } } }
    val common = HashMap<String, Int>()
    inDocs.values.forEach { found -> found.forEach { common.merge(it, 1, Int::plus) } }
    fun score(doc: Document): Double {
        val names = (listOf(doc.title) + aliasesOf(doc)).map { it.lowercase().filterNot(Char::isWhitespace) }
        val named = names.filter { it.length >= 2 && it in flat }.maxOfOrNull { it.length } ?: 0
        return named * 5.0 + inDocs.getValue(doc).sumOf { 1.0 / common.getValue(it) }
    }
    return documents.map { it to score(it) }.sortedByDescending { it.second }.take(limit).map { it.first }
}

/** 단락에서 농담을 뺀다. AI가 필요 없다. */
fun Wiki.withoutJokes(docId: Long, section: Int, now: Long): Change? {
    val doc = byId.getValue(docId)
    val sections = doc.sections.toMutableList()
    val old = sections[section]
    val lines = old.lines.mapNotNull { line ->
        val parts = sentences(line)
        if (parts.none(::isJoke)) line else parts.filterNot(::isJoke).joinToString("").trimEnd().ifEmpty { null }
    }
    if (lines == old.lines) return null
    sections[section] = old.copy(lines = lines)
    return revise(doc, Editor.ME, "‘${old.title}’ 단락의 농담을 뺌", doc.content.copy(body = sections.toBody()), now)
}

/** 틀린 문장을 바로잡는다. 맞는 내용은 메모로 남아 새 근거가 된다. */
fun Wiki.correct(docId: Long, section: Int, wrong: String, right: String, now: Long): Change {
    val doc = byId.getValue(docId)
    val memo = Memo((memoById.keys.maxOrNull() ?: 0) + 1, now, right.trim())
    val old = doc.sections[section]
    var done = false
    val lines = old.lines.map { line ->
        sentences(line).joinToString("") { sentence ->
            if (done || sentence != wrong) return@joinToString sentence
            done = true
            val fixed = asWritten(memo.text.replace(Regex("""\s*\n\s*"""), " ")) + "[^${memo.id}]"
            // 표의 줄은 앱이 알아서 나눌 수 없어, 틀린 줄을 두고 맞는 내용을 마지막 칸에 적는다.
            if (isRow(sentence)) return@joinToString sentence.trimEnd().removeSuffix("|").trimEnd() + "<br>$FIXED ${fixed.replace("|", "/")} |"
            val lead = Regex("""^\s*(?:>\s*)?(?:[-*+]\s+(?:\[[ xX]\]\s+)?|\d{1,3}[.)]\s+)?""").find(sentence)!!.value
            lead + fixed + sentence.takeLastWhile(Char::isWhitespace)
        }
    }
    if (!done) throw EditRefused(EditRefused.Reason.CHANGED_MEANWHILE)
    val body = doc.sections.mapIndexed { i, s -> if (i == section) s.copy(lines = lines) else s }.toBody()
    return revise(doc, Editor.ME, "‘${old.title}’ 단락의 틀린 내용을 바로잡음", doc.content.copy(body = body), now).copy(memos = listOf(memo))
}
