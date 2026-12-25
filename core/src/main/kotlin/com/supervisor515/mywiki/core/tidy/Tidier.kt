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

/** 한 번에 보여 줄 문서와 옛 메모의 글자 수 */
private const val MAX_SHOWN = 60_000
private const val MAX_SOURCES = 20_000

/** 문서 목록에 올릴 개수. 더 많으면 메모와 가까운 것만 올린다. */
private const val MAX_LISTED = 200

/** 코드를 볼지 묻는 횟수. 처음은 커밋 기록만 보여 주고, 두 번까지 고른 것을 보여 준다. */
private const val MAX_LOOKS = 3
private const val MAX_NOTES = 40
private const val MAX_NOTE = 500

private val QUOTED = Regex("“(.+?)”")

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
        // 문서를 다시 짜는 일에는 메모가 없다.
        val memo = if (task.docId != null) Memo(task.memoId, now, "") else wiki.memoById.getValue(task.memoId)
        val run = Run(wiki, memo, task, options, now, from, save)
        if (task.docId == null && task.wrong == null && !task.research && commitRepo(memo.text) == null && isDocument(memo.text)) return run.shelve()
        if (task.docId != null) return run.organize()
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
        private val organized = task.docId?.let(wiki.byId::get)?.takeUnless { it.gone || it.locked }

        /** 앱이 모아 온 커밋이다. 간추려 쓰는 것이 맞으므로 빠진 숫자를 따지지 않고, 로그를 문서에 그대로 붙이지도 않는다. */
        private val commits = task.wrong == null && commitRepo(first.text) != null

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
            looked = progress.looks > 0, prompt = PROMPT_VERSION, calls = progress.calls, tokens = progress.tokens,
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
            if (progress.written != null && stale(wiki, progress)) {
                update(progress.copy(step = TidyStep.WRITE, written = null, rewritten = false))
            }
            val documents = progress.documents.mapNotNull(wiki::find).distinctBy { it.id }
            if (task.wrong != null && documents.isEmpty()) return Tidied(Change(), report(null))
            val sources = sourcesFor(documents)
            val research = progress.research
            val prompt = Prompts.write(wiki, memo, documents, sources, progress.home, task, options, zone, research)
            val base = documents.associate { it.id to it.rev }
            val known = (sources + memo).associateBy { it.id }

            var raw = ""
            var written = progress.written
            if (written == null) {
                raw = send(prompt)
                written = parseAnswer(raw)
                update(progress.copy(step = TidyStep.REVIEW, written = written, base = base))
            }
            while (true) {
                val answer = written
                val assembly = answer?.let { assemble(it, base.keys) }
                val evidence = Evidence(known, zone, research, answer?.sums.orEmpty(), task.wrong?.let(::refsIn)?.toSet(), documents)
                val problems = when {
                    assembly == null -> listOf("답을 정해진 형식으로 읽을 수 없다.")
                    else -> assembly.problems + evidence.wrongSums + assembly.edited.flatMap { it.check(evidence) } +
                        if (task.wrong == null && !task.research && !commits && assembly.skipped.isEmpty()) missingFrom(memo, assembly.edited, zone) else emptyList()
                }.ifEmpty { review(assembly!!, known.values, answer) }
                if (problems.isEmpty()) return finish(assembly!!)
                if (progress.rewritten) {
                    if (commits) return salvage(written ?: Written(), evidence(known, documents), base.keys, problems)
                    if (task.wrong != null || task.research) return Tidied(Change(), report(null).copy(problems = problems))
                    val home = task.target ?: written?.documents?.firstOrNull { wiki.find(cleanTitle(it.title))?.locked != true }?.title ?: progress.home
                    return putAsWritten(home.orEmpty(), memo.text).let { Tidied(it.change, it.report.copy(asWritten = true, problems = problems)) }
                }
                raw = send(Prompts.rewrite(prompt, raw.ifEmpty { lenient.encodeToString(Written.serializer(), written ?: Written()) }, problems))
                written = parseAnswer(raw)
                update(progress.copy(written = written, rewritten = true))
            }
        }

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
                val answer = parseAnswer<Looked>(send(Prompts.look(first.text, doc, progress.notes, shown, last = progress.looks == MAX_LOOKS - 1))) ?: Looked()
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

        private fun evidence(known: Map<Long, Memo>, shown: List<Document>): (List<Sum>) -> Evidence = { Evidence(known, zone, sums = it, shown = shown) }

        /** 끝내 걸리는 단락만 빼고 나머지는 살린다. */
        fun salvage(answer: Written, evidence: (List<Sum>) -> Evidence, shown: Set<Long>, problems: List<String>): Tidied {
            val sums = answer.sums.filter { evidence(listOf(it)).wrongSums.isEmpty() }
            val proof = evidence(sums)
            fun sound(documents: List<WrittenDocument>) = assemble(answer.copy(documents = documents, sums = sums), shown).let { made ->
                made.problems.isEmpty() && made.edited.all { it.check(proof).isEmpty() }
            }
            // 검수에서 짚은 문장이 든 단락은 숫자가 맞아도 믿지 않는다.
            fun blamed(part: WrittenSection) = plain(part.text).let { text ->
                problems.any { problem -> text.lines().any { line -> line.trim().length >= 8 && line.trim() in problem } || QUOTED.find(problem)?.let { it.groupValues[1].take(40) in text } == true }
            }
            val kept = answer.documents.fold(emptyList<WrittenDocument>()) { done, doc ->
                val old = wiki.find(cleanTitle(doc.title))
                // 문서 전체를 다시 쓴 답은 일부만 받으면 나머지를 잃는다.
                if (doc.rewrite && old != null) {
                    if (doc.sections.none(::blamed) && sound(done + doc)) done + doc else done
                } else {
                    val bare = doc.copy(info = if (old == null || sound(done + doc.copy(sections = emptyList()))) doc.info else old.content.info, sections = emptyList())
                    val sections = doc.sections.filterNot(::blamed).fold(bare) { now, part ->
                        now.copy(sections = now.sections + part).takeIf { sound(done + it) } ?: now
                    }
                    if (sections.sections.isEmpty()) done else done + sections
                }
            }
            if (kept.isEmpty()) return Tidied(Change(), report(null).copy(problems = problems))
            return finish(assemble(answer.copy(documents = kept, sums = sums), shown)).let { Tidied(it.change, it.report.copy(problems = problems)) }
        }

        /**
         * 문서 하나를 다시 짠다. AI에게는 많아야 세 번 묻는다: 쓰기, 걸린 단락만 고치기, 검수.
         * 끝까지 걸리는 단락은 원래 글로 두고 나머지는 모두 살린다.
         */
        suspend fun organize(): Tidied {
            val doc = organized ?: return Tidied(Change(), report(null))
            if (progress.step == TidyStep.FIND) update(choose())
            if (progress.written != null && stale(wiki, progress)) update(progress.copy(step = TidyStep.WRITE, written = null, rewritten = false))
            val sources = sourcesFor(listOf(doc))
            val known = sources.associateBy { it.id }
            val prompt = Prompts.write(wiki, memo, listOf(doc), sources, null, task, options, zone, null, doc)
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
            val found = reviewed(assembly, known.values, result.written)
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

        fun assemble(written: Written, shown: Set<Long>, whole: Imported? = null) = wiki.assemble(
            memo, written, shown, now = now, today = today, whole = whole, research = progress.research,
            jokes = options.tone != Tone.MILD && task.mode != TidyMode.SERIOUS,
            target = organized?.title ?: task.target.takeIf { task.wrong == null }?.let { wiki.find(it)?.title ?: cleanTitle(it) },
            near = !task.research && task.docId == null && (options.near || task.wrong != null),
            free = task.wrong != null || task.research || task.docId != null,
            organize = task.docId != null,
        )

        suspend fun review(assembly: Assembly, sources: Collection<Memo>, written: Written): List<String> =
            reviewed(assembly, sources, written).map { "“${plain(it.sentence).trim()}”: ${it.why}" }

        suspend fun reviewed(assembly: Assembly, sources: Collection<Memo>, written: Written): List<Review.Problem> {
            if (assembly.edited.isEmpty()) return emptyList()
            val review = parseAnswer<Review>(send(Prompts.review(memo, sources, assembly.edited, task, zone, written, progress.research))) ?: throw TidyFailed("review_format")
            save(progress)
            return review.problems
        }

        /** AI에게 보여 줄 문서를 고른다. */
        suspend fun choose(): TidyProgress {
            if (task.docId != null) return progress.copy(step = TidyStep.WRITE, documents = listOfNotNull(organized?.title))
            if (task.research) {
                val target = task.target!!
                val found = answer(Prompts.research(wiki.find(target), target, memo.text, today))
                val research = researchFrom(found, memo.id)
                if (research.sources.isEmpty()) throw TidyFailed("no_sources")
                return progress.copy(step = TidyStep.WRITE, documents = fit(listOf(target) + wiki.around(target) + wiki.near(target, 2).map { it.title }), home = target, research = research)
            }
            val next = progress.copy(step = TidyStep.WRITE)
            if (task.wrong != null) {
                val ids = refsIn(task.wrong).toSet()
                val same = wiki.documents.filter { doc -> doc.title != task.target && !doc.locked && doc.memoIds.any(ids::contains) }
                return next.copy(documents = same.take(MAX_DOCUMENTS).map { it.title })
            }
            if (wiki.documents.sumOf { it.content.body.length } <= SMALL_WIKI) {
                return next.copy(documents = wiki.near(memo.text, Int.MAX_VALUE).map { it.title })
            }
            val target = task.target
            val picks = if (target != null) {
                listOf(target) + if (options.near) wiki.around(target) + wiki.near(memo.text, 3).map { it.title } else emptyList()
            } else {
                val found = find()
                // AI가 새 문서라고 해도, 이름이 비슷한 문서가 있으면 함께 보여 준다.
                val rest = found.related.take(4) + wiki.around(found.home) + wiki.near(found.home + "\n" + memo.text, 2).map { it.title }
                (listOf(cleanTitle(found.home)) + rest).also { return progress.copy(step = TidyStep.WRITE, home = cleanTitle(found.home), documents = fit(it)) }
            }
            return next.copy(documents = fit(picks))
        }

        /** 너무 길어지지 않게 앞에서부터 담는다. */
        fun fit(titles: List<String>): List<String> {
            var room = MAX_SHOWN
            return titles.mapNotNull(wiki::find).distinctBy { it.id }.take(MAX_DOCUMENTS)
                .filterIndexed { i, doc -> (i == 0 || doc.content.body.length <= room).also { if (it) room -= doc.content.body.length } }
                .map { it.title }
        }

        /** 고칠 문장의 근거를 다시 볼 수 있게 옛 메모를 함께 보여 준다. 다 담지 못하면 앞 문서와 새 메모를 먼저 담는다. */
        fun sourcesFor(documents: List<Document>): List<Memo> {
            var room = MAX_SOURCES
            return documents.flatMap { doc -> doc.memoIds.sortedDescending() }.distinct().filter { it != memo.id }
                .mapNotNull(wiki.memoById::get)
                // 통째로 올린 글은 문서에 그대로 들어 있다.
                .filterNot { isDocument(it.text) }
                .filter { (it.text.length <= room).also { fits -> if (fits) room -= it.text.length } }
                .sortedBy { it.id }
        }
    }

    /** 단락 하나를 짧게 줄인다. 사실을 잃었거나 줄지 않았으면 [TidyFailed] */
    suspend fun shorten(wiki: Wiki, docId: Long, section: Int, now: Long): Change {
        val doc = wiki.byId.getValue(docId)
        val old = doc.sections[section]
        val text = old.lines.joinToString("\n").trim('\n')
        val sources = refsIn(text).mapNotNull(wiki.memoById::get)
        val answer = parseAnswer<Shortened>(ask(Prompts.shorten(doc, text, sources, zone)).text)?.text ?: throw TidyFailed("shorten_format")
        val photos = old.lines.filter { photoIn(it) != null }
        val sections = doc.sections.toMutableList()
        sections[section] = old.copy(lines = answer.trim('\n').split('\n').filterNot { it.startsWith("#") || it in photos } + photos)
        val change = revise(doc, Editor.AI, "‘${old.title}’ 단락을 줄임", doc.content.copy(body = sections.toBody()), now)
        val after = change.documents.single()
        val shorter = plain(answer).length < plain(text).length
        val sound = Edited(doc, after).check(Evidence(sources.associateBy { it.id }, zone, correction = emptySet(), shown = listOf(doc))).isEmpty()
        if (!shorter || !sound) throw TidyFailed("shorten_check")
        return change
    }
}

private val MD_LINK = Regex("""\(?\[[^\[\]]*\]\((https?://[^\s()]+(?:\([^\s()]*\))?[^\s()]*)\)\)?""")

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

/** 그 사이 근거로 삼은 문서가 바뀌었는지 */
fun stale(wiki: Wiki, progress: TidyProgress): Boolean = progress.base.any { (id, rev) -> wiki.byId[id]?.rev != rev }

/** 메모의 첫 줄로 지은 제목 */
fun titleOf(memo: Memo): String {
    val first = cleanTitle(plain(memo.text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()))
    return (if (first.length > 22) first.take(22).trim() + "…" else first).ifEmpty { "제목 없는 메모" }
}

/** 상위 문서와 하위 문서 */
private fun Wiki.around(title: String): List<String> {
    val doc = find(title) ?: return emptyList()
    return listOfNotNull(doc.parentId?.let(byId::get)?.takeUnless { it.gone }?.title) + documents.filter { it.parentId == doc.id }.take(3).map { it.title }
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
            if (isRow(sentence)) return@joinToString sentence.trimEnd().removeSuffix("|").trimEnd() + "<br>바로잡음: ${fixed.replace("|", "/")} |"
            val lead = Regex("""^\s*(?:>\s*)?(?:[-*+]\s+(?:\[[ xX]\]\s+)?|\d{1,3}[.)]\s+)?""").find(sentence)!!.value
            lead + fixed + sentence.takeLastWhile(Char::isWhitespace)
        }
    }
    if (!done) throw EditRefused(EditRefused.Reason.CHANGED_MEANWHILE)
    val body = doc.sections.mapIndexed { i, s -> if (i == section) s.copy(lines = lines) else s }.toBody()
    return revise(doc, Editor.ME, "‘${old.title}’ 단락의 틀린 내용을 바로잡음", doc.content.copy(body = body), now).copy(memos = listOf(memo))
}
