package com.flickq.keyboard

import android.content.Context
import java.io.File

fun main() {
    var passed = 0
    fun test(name: String, body: () -> Unit) { body(); passed++; println("PASS $name") }
    test("endpoint coverage survives many long homophones") {
        val edges = (0..59).map { 20 to "long$it" } + listOf(1 to "particle", 4 to "short", 8 to "medium")
        val selected = HybridSearchSupport.coverEndpoints(edges, 6) { it.first }
        check(selected.map { it.first }.toSet() == setOf(1, 4, 8, 20))
        check(selected.size == 6)
        check(HybridSearchSupport.coverEndpoints(edges, 0) { it.first }.isEmpty())
    }
    test("rolling windows cover every target once and retain context") {
        for (n in listOf(1, 47, 48, 49, 64, 65, 127, 200, 512)) {
            val target = (100L until 100L + n).toList()
            val ctx = (1L..70L).toList()
            val windows = HybridSearchSupport.tokenWindows(ctx, target, 999L)!!
            check(windows.flatMap { it.ids.drop(it.targetStart) } == target)
            var offset = 0
            windows.forEach {
                check(it.ids.size <= 81)
                check(it.ids.first() == 999L)
                check(it.ids.drop(1).take(it.targetStart - 1) == (ctx + target.take(offset)).takeLast(32))
                offset += it.targetCount
            }
        }
        check(HybridSearchSupport.tokenWindows(emptyList(), List(513) { 1L }, 0L) == null)
        check(HybridSearchSupport.tokenWindows(emptyList(), emptyList(), 0L) == null)
    }
    val context = Context(File(System.getProperty("flickq.project", "source")))
    val engine = FluencyJapaneseEngine(context)
    val user = UserDictionaryStore(context)
    test("particle and longer lexical boundary both survive") {
        val m = engine.javaClass.getDeclaredMethod("segmentMatches", String::class.java, Int::class.javaPrimitiveType, Map::class.java, Map::class.java)
        m.isAccessible = true
        val edges = m.invoke(engine, "できてる", 0, emptyMap<String, List<Any>>(), emptyMap<String, List<Any>>()) as List<*>
        check(edges.map { (it as Pair<*, *>).first }.containsAll(listOf(1, 4))) { edges.toString() }
    }
    test("registered name participates inside a sentence") {
        user.save("ふりっくきゅー", "FlickQ")
        val result = engine.candidates("ふりっくきゅーをつかう")
        check(result.any { it.startsWith("FlickQを") }) { result.toString() }
    }
    test("learned name participates inside a sentence") {
        engine.learnSelection("ぜのぴあ", "ゼノピア", "", weight = 5)
        val result = engine.candidates("ぜのぴあをつかう")
        check(result.any { it.startsWith("ゼノピアを") }) { result.toString() }
    }
    test("long user word is not limited to dictionary scan length") {
        val reading = "あ".repeat(100)
        user.save(reading, "長い登録語")
        val result = engine.candidates(reading + "をつかう")
        check(result.any { it.startsWith("長い登録語を") }) { result.take(8).toString() }
    }
    test("long conversion completes deterministically with unique candidates") {
        val reading = "きょうはとうきょうにいってあしたはきょうとにいきます"
        val first = engine.candidates(reading)
        check(first.isNotEmpty() && first.size <= 64 && first.distinct() == first)
        check(first == engine.candidates(reading))
        check(first.first() == "今日は東京に行って明日は京都に行きます") { first.take(5).toString() }
        println("  long top5=${first.take(5)}")
    }
    test("prepared local conversion never waits for or loads neural model") {
        check(engine.pretrainedModelStatus().reason == "not initialized")
        val reading = "きょうはとうきょうにいってあしたはきょうとにいきます"
        val prepared = engine.prepareConversion(reading, "", true)
        check(prepared.local == engine.candidates(reading))
        check(engine.pretrainedModelStatus().reason == "not initialized")
        check(prepared.refine() == prepared.local)
    }
    test("request snapshots keep separate readings and low accuracy skips AI") {
        val first = engine.prepareConversion("にほんご", "", false)
        val second = engine.prepareConversion("とうきょう", "", false)
        check(first.local != second.local)
        check(first.refine() == first.local)
        check(second.refine() == second.local)
    }
    test("missing neural model retains local candidates") {
        val values = engine.candidates("にほんごのへんかん")
        val result = engine.rankHighAccuracyPipeline("にほんごのへんかん", "", values)
        check(result.toSet() == values.toSet())
    }
    test("interruption aborts conversion") {
        Thread.currentThread().interrupt()
        check(engine.candidates("ながいぶんしょうをへんかんする").isEmpty())
        Thread.interrupted()
    }
    test("learning clear removes new segment index") {
        engine.clearLearning()
        val result = engine.candidates("ぜのぴあをつかう")
        check(result.none { it.startsWith("ゼノピアを") })
    }
    test("sequence counts persist, saturate, stop at punctuation and clear") {
        val model = JapaneseSequenceModel(context)
        model.clear()
        repeat(8) { model.learn(listOf("東京", "に", "行きます")) }
        val saved = JapaneseSequenceModel(context)
        check(JapaneseSequenceModel.bonus(saved.snapshot(), "東京", "に") > 0.0)
        check(JapaneseSequenceModel.bonus(saved.snapshot(), "大阪", "に") == 0.0)
        repeat(200) { model.learn(listOf("東京", "に")) }
        check(JapaneseSequenceModel.bonus(model.snapshot(), "東京", "に") <= 0.8)
        model.learn(listOf("今日は。", "明日"))
        check(JapaneseSequenceModel.bonus(model.snapshot(), "今日は。", "明日") == 0.0)
        for (i in 0..1100) model.learn(listOf("単語$i", "続き"))
        check(model.snapshot().size == 1024)
        model.clear()
        check(JapaneseSequenceModel(context).snapshot().isEmpty())
    }
    test("selected lattice boundaries train transitions for a different sentence") {
        val engine2 = engine
        val reading = "きょうとにいきます"
        val chosen = "教徒に行きます"
        val options = engine2.candidates(reading)
        check(chosen in options) { options.toString() }
        val target = "あしたはきょうとにいきます"
        val before = engine2.candidates(target)
        repeat(12) {
            engine2.candidates(reading)
            engine2.learnSelection(reading, chosen, "")
        }
        val learned = JapaneseSequenceModel(context).snapshot()
        check(JapaneseSequenceModel.bonus(learned, "教徒", "に") > 0.0)
        val after = engine2.candidates(target)
        val result = "明日は教徒に行きます"
        check(result in after) { after.toString() }
        check(before.indexOf(result) < 0 || after.indexOf(result) <= before.indexOf(result))
        println("  transfer rank: ${before.indexOf(result)} -> ${after.indexOf(result)} (zero based)")
        engine2.clearLearning()
        check(JapaneseSequenceModel(context).snapshot().isEmpty())
    }
    test("context prediction beats unrelated recent frequency and respects limits") {
        engine.clearLearning()
        engine.learnNext("東京", "へ出発", 2)
        repeat(30) { engine.learnCommitted("", "無関係な常用句", 5) }
        check(engine.nextCandidates("東京").first() == "へ出発")
        check(engine.nextCandidates("東京", 0).isEmpty())
        check(engine.nextCandidates("東京", -1).isEmpty())
        check(engine.nextCandidates("東京", 1) == listOf("へ出発"))
        check(engine.nextCandidates("東京。").first() == "無関係な常用句")
        engine.clearLearning()
    }
    test("longer context wins over frequent shorter context") {
        engine.learnNext("明日 東京", "で会います", 2)
        repeat(20) { engine.learnNext("大阪 東京", "へ戻ります", 5) }
        val result = engine.nextCandidates("明日 東京")
        check(result.first() == "で会います") { result.toString() }
        engine.clearLearning()
    }
    test("selected sentence supplies next word without a transformer") {
        val reading = "きょうとにいきます"
        engine.candidates(reading)
        engine.learnSelection(reading, "教徒に行きます", "")
        check(engine.nextCandidates("教徒").first() == "に") { engine.nextCandidates("教徒").toString() }
        val saved = JapaneseSequenceModel(context)
        check(saved.next("教徒")["に"] == 1)
        check(saved.next("徒").isEmpty())
        check(saved.next("教徒。").isEmpty())
        engine.clearLearning()
        check(JapaneseSequenceModel(context).next("教徒").isEmpty())
    }
    test("reported foreign name keeps its boundary before adjective") {
        engine.clearLearning()
        val result = engine.candidates("かーるはいんつるんめにげがすごすぎる")
        println("  reported top5=${result.take(5)}")
        check(result.take(3).any { it in setOf(
            "カールハインツ・ルンメニゲが凄すぎる", "カールハインツ・ルンメニゲがすごすぎる",
            "カールハインツルンメニゲが凄すぎる", "カールハインツルンメニゲがすごすぎる"
        ) }) { result.take(8).toString() }
        val other = engine.candidates("るんめにげはつよすぎる")
        check(other.take(3).any { it == "ルンメニゲは強すぎる" }) { other.take(8).toString() }
    }
    test("adjective morphology generalizes without inflecting nouns ending in i") {
        for ((reading, expected) in listOf("すごすぎた" to "凄すぎた", "たかすぎる" to "高すぎる",
            "ながくなかった" to "長くなかった", "むずかしすぎて" to "難しすぎて")) {
            val result = engine.candidates(reading)
            check(expected in result.take(5)) { "$reading: ${result.take(5)}" }
        }
        val method = engine.javaClass.getDeclaredMethod("segmentMatches", String::class.java, Int::class.javaPrimitiveType, Map::class.java, Map::class.java)
        method.isAccessible = true
        val edges = method.invoke(engine, "せかすぎる", 0, emptyMap<String, List<Any>>(), emptyMap<String, List<Any>>()) as List<*>
        check(edges.none { (it as Pair<*, *>).second.toString().contains("surface=世すぎる") })
    }
    test("literal suffix shown and committed once including repeated punctuation") {
        val bases = listOf("凄すぎる", "凄すぎる！")
        for (suffix in listOf("", "！", "！！！", "123", "★？")) {
            for (base in bases) {
                val displayed = HybridSearchSupport.displayCandidate(base, suffix)
                val resolved = HybridSearchSupport.resolveCandidate(displayed, bases, suffix)
                check(resolved == base)
                check(resolved + suffix == displayed)
            }
        }
    }
    test("indexed prefix lookup matches linear search boundaries") {
        val sorted = listOf("あ", "あい", "あいす", "か", "かーる", "ん")
        for (key in listOf("", "あ", "あい", "あう", "か", "かーる", "ん", "んん")) {
            val actual = sorted.drop(HybridSearchSupport.lowerBound(sorted, key)).takeWhile { it.startsWith(key) }
            check(actual == sorted.filter { it.startsWith(key) })
        }
    }
    test("symbol readings available in fast and full conversion") {
        for ((reading, symbol) in listOf("ほし" to "★", "はーと" to "♥", "やじるし" to "→", "びっくり" to "！")) {
            check(symbol in engine.fastCandidates(reading)) { reading }
            check(symbol in engine.candidates(reading)) { reading }
        }
    }
    test("phrase preview supplies conversion before full ranking and respects cancellation") {
        val cases = listOf("きょうはとうきょうにいく", "かーるはいんつるんめにげがすごすぎる")
        for (reading in cases) {
            val preview = engine.previewCandidates(reading)
            check(preview.isNotEmpty() && preview.size <= 16)
            check(preview.none { it == reading })
            println("  preview: ${preview.take(2)}")
        }
        Thread.currentThread().interrupt()
        check(engine.previewCandidates(cases.first()).isEmpty())
        Thread.interrupted()
    }
    test("literal reading stays first across candidate updates with punctuation") {
        for (items in listOf(listOf("アオアシ"), listOf("青足", "あおあし", "アオアシ"))) {
            val pinned = HybridSearchSupport.withReadingFirst("あおあし", items)
            check(pinned.first() == "あおあし")
            check(pinned.count { it == "あおあし" } == 1)
            check(pinned.containsAll(items))
            val shown = HybridSearchSupport.displayCandidate(pinned.first(), "？")
            check(shown == "あおあし？")
            check(HybridSearchSupport.resolveCandidate(shown, pinned, "？") == "あおあし")
        }
    }
    test("web corpus model records real training volume and scores finite values") {
        val model = CorpusLanguageModel.load(context, "jp_web_corpus_lm_v1.bin")!!
        check(model.metadata.trainingUnits >= 1000000)
        check(model.metadata.trainingLines >= 1000)
        check(model.score("今日は", "東京に行きます").isFinite())
        check(model.metadata.bucketBits == 17)
    }
    test("colloquial conversion and unfinished sentence completion") {
        val engine = FluencyJapaneseEngine(context)
        check("推し活" in engine.fastCandidates("おしかつ"))
        check("バズった" in engine.candidates("ばずった"))
        val values = engine.candidates("きょうはとうきょ")
        check(values.any { it.startsWith("今日は東京") }) { values.toString() }
    }
    test("additional public text model loads") {
        val model = CorpusLanguageModel.load(context, "jp_dialogue_corpus.bin")!!
        check(model.metadata.trainingUnits > 100000)
        check(model.score("今日は", "楽しかった").isFinite())
    }
    test("added long proper name converts as a whole") {
        val engine = FluencyJapaneseEngine(context)
        check("アーリング・ブラウト・ハーランド" in engine.candidates("あーりんぐぶらうとはーらんど"))
    }
    test("reported creator name and complete noun do not expand to unrelated phrases") {
        val engine = FluencyJapaneseEngine(context)
        for ((reading, expected) in listOf("ひかきんのうた" to "ヒカキンの歌", "せいきんのうた" to "セイキンの歌", "ひかきんのどうが" to "ヒカキンの動画")) {
            val values = engine.candidates(reading)
            println("  report: $reading -> $values")
            check(expected in values.take(3)) { values.toString() }
            check(values.none { it.contains("歌合せ") || it.contains("歌合わせ") })
        }
    }
    test("unknown name can remain kana instead of invented kanji") {
        val engine = FluencyJapaneseEngine(context)
        val values = engine.candidates("みけぽよのうた")
        println("  unknown: $values")
        check("みけぽよの歌" in values.take(5)) { values.toString() }
    }
    test("new corpus trained on at least two billion counted words") {
        val words = WordCorpusLanguageModel.load(context)!!
        val chars = CorpusLanguageModel.load(context, "jp_billion_char_lm.bin")!!
        check(words.trainingWords >= 2_000_000_000L)
        check(words.trainingDocuments == chars.metadata.trainingLines)
        check(words.score(listOf("東京"), listOf("に", "行く")).isFinite())
        check(words.score(emptyList(), emptyList()) == 0.0)
    }
    test("Kotlin word hashes and scores agree with native training reference") {
        val root = File(System.getProperty("flickq.project"))
        val model = File(root, "tests/fixtures/native-word-lm.bin").inputStream().use(WordCorpusLanguageModel::load)
        val expected = File(root, "tests/fixtures/native-word-score.txt").readText().trim().toDouble()
        check(kotlin.math.abs(model.score(listOf("ヒカキン"), listOf("の", "歌")) - expected) < 1e-10)
        check(model.score(listOf("東京", "。"), listOf("歌")) == model.score(emptyList(), listOf("歌")))
        check(runCatching { WordCorpusLanguageModel.load(java.io.ByteArrayInputStream(byteArrayOf(1, 2))) }.isFailure)
    }
    test("immediate and preview candidates never load the large corpus models") {
        val fresh = FluencyJapaneseEngine(context)
        fresh.fastCandidates("ひかきんのうた")
        fresh.previewCandidates("ひかきんのうた")
        for (name in listOf("billionCharacterModel", "billionWordModel")) {
            val field = fresh.javaClass.getDeclaredField(name + "\$delegate")
            field.isAccessible = true
            check(!(field.get(fresh) as Lazy<*>).isInitialized())
        }
    }
    test("everyday sentences convert with verb inflections and auxiliaries") {
        val engine = FluencyJapaneseEngine(context)
        val cases = listOf(
            "でんしゃがおくれています" to "電車が遅れています",
            "しゃしんをとりました" to "写真を撮りました",
            "てがみをかきました" to "手紙を書きました",
            "はしをわたります" to "橋を渡ります",
            "おかねをはらいました" to "お金を払いました",
            "でんわをかけました" to "電話を掛けました",
            "かぎをかけました" to "鍵を掛けました",
            "しゅくだいをわすれました" to "宿題を忘れました",
            "あたらしいくつをかいました" to "新しい靴を買いました",
            "ともだちとあそびました" to "友達と遊びました",
            "くすりをのみました" to "薬を飲みました",
            "でんきをけしました" to "電気を消しました",
            "まどをあけました" to "窓を開けました",
            "ねこがいます" to "猫がいます",
            "いぬとさんぽしました" to "犬と散歩しました",
            "あめがふっています" to "雨が降っています",
            "せんたくものをほしました" to "洗濯物を干しました",
            "こうえんをあるきました" to "公園を歩きました",
            "きかいがこわれました" to "機械が壊れました",
            "わたしはきょうとへいきたいです" to "私は京都へ行きたいです",
            "あしたはあめがふるかもしれません" to "明日は雨が降るかもしれません",
            "はれのちくもりです" to "晴れのち曇りです",
            "いいかんじです" to "いい感じです",
            "かいぎはさんじからです" to "会議は三時からです"
        )
        for ((reading, expected) in cases) {
            val values = engine.candidates(reading)
            check(expected in values.take(5)) { "$reading -> ${values.take(5)}" }
        }
        // The strongest everyday cases should lead the list, not merely appear.
        for ((reading, expected) in listOf(
            "でんしゃがおくれています" to "電車が遅れています",
            "しゃしんをとりました" to "写真を撮りました",
            "てがみをかきました" to "手紙を書きました",
            "ねこがいます" to "猫がいます"
        )) {
            check(engine.candidates(reading).firstOrNull() == expected) { "$reading" }
        }
    }
    test("large lexicon verbs gain inflected forms on demand") {
        val engine = FluencyJapaneseEngine(context)
        check("許しました" in engine.candidates("ゆるしました")) { engine.candidates("ゆるしました").toString() }
        check("頼みました" in engine.candidates("たのみました").take(3))
        check("狙いました" in engine.candidates("ねらいました").take(3))
        check("許しています" in engine.candidates("ゆるしています").take(5)) { engine.candidates("ゆるしています").take(5).toString() }
        // Materialized index stays core-sized: forms are synthesized, not expanded.
        val field = engine.javaClass.getDeclaredField("inflectedExact")
        field.isAccessible = true
        val index = field.get(engine) as Map<*, *>
        check(index.size < 10000) { "inflectedExact keys=${index.size}" }
    }
    test("numeric expressions convert for dates, times and counters") {
        val engine = FluencyJapaneseEngine(context)
        val cases = listOf(
            "さんがつじゅうごにち" to "三月十五日",
            "じゅうにがつにじゅうごにち" to "十二月二十五日",
            "いちがつついたち" to "一月一日",
            "ごじはんにおきました" to "五時半に起きました",
            "さんぽんください" to "三本ください",
            "ごひきのねこ" to "五匹の猫",
            "ななまいのしゃしん" to "七枚の写真",
            "にせんえんです" to "二千円です",
            "さんまんえんのとけい" to "三万円の時計",
            "ひゃくえんだま" to "百円玉",
            "じゅっこのたまご" to "十個の卵",
            "いっかい" to "一回"
        )
        for ((reading, expected) in cases) {
            val values = engine.candidates(reading)
            check(expected in values.take(5)) { "$reading -> ${values.take(5)}" }
        }
        // Place-name collision: せんだい must stay 仙台, not 千台.
        check("仙台のずんだ" in engine.candidates("せんだいのずんだ").take(5)) {
            engine.candidates("せんだいのずんだ").take(5).toString()
        }
    }
    test("potential, obligation, desire and passive forms are generated") {
        val engine = FluencyJapaneseEngine(context)
        val cases = listOf(
            "かえません" to "買えません",
            "いそがなければ" to "急がなければ",
            "いきましょう" to "行きましょう",
            "たべられました" to "食べられました",
            "べんきょうしなければ" to "勉強しなければ",
            "あしたまでにていしゅつしなければなりません" to "明日までに提出しなければなりません"
        )
        for ((reading, expected) in cases) {
            val values = engine.candidates(reading)
            check(expected in values.take(5)) { "$reading -> ${values.take(5)}" }
        }
    }
    test("selection learning promotes the chosen homophone surface") {
        val engine = FluencyJapaneseEngine(context)
        engine.clearLearning()
        val reading = "かんじをたのみました"
        val chosen = "幹事を頼みました"
        val before = engine.candidates(reading)
        check(chosen in before) { before.take(8).toString() }
        repeat(3) {
            engine.learnSelection(reading, chosen, "", alternatives = before.take(5), weight = 5)
        }
        val after = engine.candidates(reading)
        check(after.indexOf(chosen) < before.indexOf(chosen)) {
            "before=${before.indexOf(chosen)} after=${after.indexOf(chosen)}"
        }
        check(after.indexOf(chosen) in 0..4) { after.take(6).toString() }
        engine.clearLearning()
    }
    println("$passed regression groups passed")
}
