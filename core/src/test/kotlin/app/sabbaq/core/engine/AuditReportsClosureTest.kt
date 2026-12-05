package app.sabbaq.core.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit reports 08–11, the parts first left (2026-11-26), each test failing on the code before its fix. */
class AuditReportsClosureTest {
    // 08 UPG-01.3: «No rejection penalty» held the word «reject» and was taken for the reject control.
    @Test fun upg01_3_a_latin_reject_word_is_whole_and_arabic_keeps_its_forms() {
        val lex = JeenyLexicon()
        assertFalse(lex.reject.found("No rejection penalty"))
        assertTrue(lex.reject.found("Reject"))
        assertTrue(lex.reject.found("reject offer"))
        assertTrue(lex.reject.found("رفض"))
        assertTrue("Arabic with its article still matches", lex.reject.found("الرفض"))
    }

    // 11 UPG-09: the replay passed a profile that harmed a sample (exit 0 always); now each harm has its name.
    @Test fun upg09_the_replay_gate_names_every_harm() {
        fun o(accept: Boolean, price: Double? = null, trip: Boolean = false, miss: String? = null, b: app.sabbaq.core.Bounds? = null) =
            SampleReplay.Outcome(accept, 4, price, trip, miss, acceptBounds = b, height = 2400)
        val button = app.sabbaq.core.Bounds(60, 2136, 1020, 2280)
        org.junit.Assert.assertEquals("not_an_offer_made_offer", SampleReplay.harm(o(false), o(true, 20.0, b = button)))
        org.junit.Assert.assertEquals("not_an_offer_made_offer", SampleReplay.harm(o(false, trip = true), o(true, 20.0, b = button)))
        org.junit.Assert.assertEquals("offer_lost", SampleReplay.harm(o(true, 20.0, b = button), o(false)))
        org.junit.Assert.assertEquals("fare_changed", SampleReplay.harm(o(true, 20.0, b = button), o(true, 2.0, b = button)))
        org.junit.Assert.assertEquals("target_too_tall", SampleReplay.harm(o(false, miss = "no_accept"), o(true, 20.0, b = app.sabbaq.core.Bounds(0, 800, 1080, 2400))))
        org.junit.Assert.assertEquals("target_off_screen", SampleReplay.harm(o(false, miss = "no_accept"), o(true, 20.0, b = app.sabbaq.core.Bounds(0, 2300, 1080, 2500))))
        // The repair itself: a missed offer read at its fare on the real button is no harm.
        org.junit.Assert.assertNull(SampleReplay.harm(o(false, miss = "no_minutes"), o(true, 20.0, b = button)))
    }

    // 11 UPG-14: the fixed negative set the replay guards with is read by the built-in engine as no offer at all, and
    // the shared parser reads every node of it.
    @Test fun upg14_the_fixed_negative_screens_are_no_offers() {
        val file = listOf("scripts/engine_repair/negatives/fixed.json", "../scripts/engine_repair/negatives/fixed.json")
            .map { java.io.File(it) }.first { it.exists() }
        val rows = kotlinx.serialization.json.Json.parseToJsonElement(file.readText(Charsets.UTF_8)) as kotlinx.serialization.json.JsonArray
        assertTrue(rows.size >= 8)
        for (row in rows) {
            val o = row as kotlinx.serialization.json.JsonObject
            val raw = o["nodes"] as kotlinx.serialization.json.JsonArray
            val nodes = SampleReplay.nodesOf(raw)
            org.junit.Assert.assertEquals("every node parsed", raw.size, nodes.size)
            val provider = (o["provider"] as kotlinx.serialization.json.JsonPrimitive).content
            val read = SampleReplay.read(SampleReplay.tree(nodes)!!, provider, EngineConfig())
            assertFalse("${o["id"]} is no offer", read.offer)
        }
    }

    // 11 UPG-13: a draft written from two missed screens parses on the phones, reads them as offers once live, and
    // never takes a screen that is no offer.
    @Test fun upg13_a_draft_profile_from_missed_screens() {
        fun card(fare: String) = FakeNode(rect = app.sabbaq.core.Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "يبعُد  دقائق", rect = app.sabbaq.core.Bounds(60, 1300, 1020, 1360)),
            FakeNode(text = "$fare ر.س", rect = app.sabbaq.core.Bounds(60, 1400, 1020, 1460)),
            FakeNode(text = "حي الملقا", rect = app.sabbaq.core.Bounds(60, 1600, 1020, 1660)),
            FakeNode(text = "قبول العرض", isClickable = true, rect = app.sabbaq.core.Bounds(60, 2136, 1020, 2280))))
        val home = FakeNode(rect = app.sabbaq.core.Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "أنت متصل", rect = app.sabbaq.core.Bounds(60, 300, 1020, 360)),
            FakeNode(text = "قطع الاتصال", isClickable = true, rect = app.sabbaq.core.Bounds(60, 2136, 1020, 2280))))
        val draft = ProfileDraft.draft("jeeny", "24.9.0", listOf(card("25.50"), card("31")), listOf(home))!!
        org.junit.Assert.assertEquals("shadow", (draft["mode"] as kotlinx.serialization.json.JsonPrimitive).content)
        val live = kotlinx.serialization.json.JsonObject(draft + ("mode" to kotlinx.serialization.json.JsonPrimitive("live")))
        val policy = EnginePolicy.parse(kotlinx.serialization.json.buildJsonObject {
            put("version", kotlinx.serialization.json.JsonPrimitive(1))
            put("body", kotlinx.serialization.json.buildJsonObject {
                put("schema", kotlinx.serialization.json.JsonPrimitive(5))
                put("profiles", kotlinx.serialization.json.JsonArray(listOf(live)))
            })
        }).getOrThrow()
        val read = RideApps.read(RideApp.JEENY, card("25.50"), 2400, EngineConfig(policy = policy), null, { 0L },
            minutesSettled = true, appVersion = "24.9.0")
        assertTrue("the missed card is an offer with the draft", read?.acceptNode != null)
        org.junit.Assert.assertEquals(25.5, read?.price ?: -1.0, 0.001)
        assertTrue(RideApps.read(RideApp.JEENY, home, 2400, EngineConfig(policy = policy), null, { 0L }, minutesSettled = true,
            appVersion = "24.9.0")?.acceptNode == null)
        org.junit.Assert.assertNull("no accept control shared: no draft", ProfileDraft.draft("jeeny", "24.9.0", listOf(home), emptyList()))
    }

    // 11 UPG-02 (3): the one gate (host tool and the server's writer through the JS package) refuses a profile that taps
    // a screen of the fixed negative set, and passes nothing that applies to no sample.
    @Test fun upg02_the_shared_gate_refuses_a_negative_made_offer() {
        val file = listOf("scripts/engine_repair/negatives/fixed.json", "../scripts/engine_repair/negatives/fixed.json")
            .map { java.io.File(it) }.first { it.exists() }
        val negatives = kotlinx.serialization.json.Json.parseToJsonElement(file.readText(Charsets.UTF_8)) as kotlinx.serialization.json.JsonArray
        val bad = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"id":"bad_home","app":"jeeny","versions":{"from":"1.0","to":"99.0"},"mode":"shadow","kind":"offer",
               "when":[{"starts":"قطع الاتصال"}],"accept":{"find":[{"starts":"قطع الاتصال"}]}}""") as kotlinx.serialization.json.JsonObject
        val r = ProfileGate.check(kotlinx.serialization.json.JsonArray(emptyList()), bad, null, negatives)
        assertFalse(r.passes)
        assertTrue(r.harms.toString(), r.harms.any { it.endsWith(":negative_made_offer") })
        val summary = ProfileGate.summary(r).toString()
        assertTrue(summary, summary.contains("\"passes\":false"))
    }

    // The server's writer guards with the same negative screens as the host tool: its deployed copy is the file itself.
    @Test fun upg02_the_writer_ships_the_same_negative_screens() {
        fun find(path: String) = listOf(path, "../$path").map { java.io.File(it) }.first { it.exists() }
        val norm = { f: java.io.File -> f.readText(Charsets.UTF_8).replace("\r\n", "\n") }
        org.junit.Assert.assertEquals(norm(find("scripts/engine_repair/negatives/fixed.json")),
            norm(find("supabase/functions/engine-autoheal/negatives.json")))
    }

    // 08 UPG-07 / 12 §2.3: with a live profile each node is read from the system once per frame, not once per walk, and
    // the offer's accept node is the live one (its tap).
    @Test fun upg07_one_read_of_the_tree_per_frame_with_a_live_profile() {
        class Counting(val n: FakeNode, val reads: IntArray) : UiNode by n {
            override val text: String? get() { reads[0]++; return n.text }
            override fun child(index: Int): UiNode? = n.child(index)?.let { Counting(it as FakeNode, reads) }
        }
        val card = FakeNode(rect = app.sabbaq.core.Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "يبعد 4 دقائق", rect = app.sabbaq.core.Bounds(60, 1300, 1020, 1360)),
            FakeNode(text = "25.50 ر.س", rect = app.sabbaq.core.Bounds(60, 1400, 1020, 1460)),
            FakeNode(text = "قبول العرض", isClickable = true, rect = app.sabbaq.core.Bounds(60, 2136, 1020, 2280))))
        val profile = """{"version":2,"body":{"schema":5,"profiles":[{"id":"p_live","app":"jeeny","versions":{"from":"1.0","to":"99.0"},"mode":"live","kind":"offer",
            "when":[{"starts":"قبول العرض"}],"accept":{"find":[{"starts":"قبول العرض"}]},"price":{"find":[{"contains":"ر.س"}],"take":"currency_number","range":[1,800]},
            "minutes":{"find":[{"contains":"يبعد"}],"take":"number","range":[0,120]}}]}}"""
        val policy = EnginePolicy.parse(kotlinx.serialization.json.Json.parseToJsonElement(profile) as kotlinx.serialization.json.JsonObject).getOrThrow()
        val reads = IntArray(1)
        val root = Counting(card, reads)
        val ride = RideApps.read(RideApp.JEENY, root, 2400, EngineConfig(policy = policy), null, { 0L }, minutesSettled = true, appVersion = "24.1.0")
        assertTrue("an offer", ride?.acceptNode != null)
        assertTrue("the tap goes to the live node, not the snapshot", ride?.acceptNode !is SnapshotNode)
        org.junit.Assert.assertTrue("each of the 4 nodes' text read once: ${reads[0]}", reads[0] <= 4)
    }

    // 08 UPG-07 / 12 §2.3, schema 13: a field's «exclude» keeps a fee line from being the fare; a policy using it is schema
    // 13, and an older package gets it without that profile.
    @Test fun upg07_schema13_exclude_guards_a_field() {
        val card = FakeNode(rect = app.sabbaq.core.Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "رسوم الإلغاء 5 ر.س", rect = app.sabbaq.core.Bounds(60, 1200, 1020, 1260)),
            FakeNode(text = "يبعد 4 دقائق", rect = app.sabbaq.core.Bounds(60, 1300, 1020, 1360)),
            FakeNode(text = "25.50 ر.س", rect = app.sabbaq.core.Bounds(60, 1400, 1020, 1460)),
            FakeNode(text = "قبول العرض", isClickable = true, rect = app.sabbaq.core.Bounds(60, 2136, 1020, 2280))))
        fun policy(schema: Int, exclude: Boolean) = EnginePolicy.parse(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"version":3,"body":{"schema":$schema,"profiles":[{"id":"p_fee","app":"jeeny","versions":{"from":"1.0","to":"99.0"},"mode":"live","kind":"offer",
            "when":[{"starts":"قبول العرض"}],"accept":{"find":[{"starts":"قبول العرض"}]},
            "price":{"find":[{"contains":"ر.س"}]${if (exclude) ""","exclude":[{"contains":"رسوم"}]""" else ""},"take":"currency_number","range":[1,800]},
            "minutes":{"find":[{"contains":"يبعد"}],"take":"number","range":[0,120]}}]}}""") as kotlinx.serialization.json.JsonObject)
        fun price(p: EnginePolicy) = RideApps.read(RideApp.JEENY, card, 2400, EngineConfig(policy = p), null, { 0L }, minutesSettled = true, appVersion = "24.1.0")?.price
        org.junit.Assert.assertEquals("without exclude the fee line is taken", 5.0, price(policy(13, false).getOrThrow()) ?: -1.0, 0.001)
        org.junit.Assert.assertEquals("with exclude the fare", 25.5, price(policy(13, true).getOrThrow()) ?: -1.0, 0.001)
        val refused = policy(12, true).exceptionOrNull() as? EnginePolicy.Invalid
        assertTrue("schema 12 refuses it: ${refused?.errors}", refused?.errors.orEmpty().contains("schema_needs_13"))
        val raw = """{"version":3,"body":{"schema":13,"profiles":[{"id":"p_fee","price":{"find":[{"contains":"ر.س"}],"exclude":[{"contains":"رسوم"}]}},{"id":"p_plain","price":{"find":[{"contains":"ر.س"}]}}]}}"""
        val older = EnginePolicy.forPackage(raw, 12)
        assertTrue("the plain profile stays", "p_plain" in older)
        assertFalse("the exclude profile is left out for a package before 13", "p_fee" in older)
        assertTrue("\"schema\":12" in older)
        org.junit.Assert.assertEquals("a package of 13 takes it whole", raw, EnginePolicy.forPackage(raw, 13))
    }

    // 12 §2.1: «مقبول» and «Accepted» are statuses, never the strong accept word; the buttons still are.
    @Test fun strong_accept_starts_a_word() {
        val lex = JeenyLexicon()
        for (t in listOf("مقبول", "طلبك مقبول", "accepted", "acceptance rate 90%")) assertFalse(t, lex.strongAccept.found(t))
        for (t in listOf("قبول", "قبول العرض", "القبول", "accept", "accept order", "ACCEPT")) assertTrue(t, lex.strongAccept.found(t.lowercase()))
    }

    // 09 P0-5 (2): the full aim read on the main thread is measured in the fleet, in bands a telemetry reason allows.
    @Test fun p0_5_the_full_aim_read_is_reported_in_bands() {
        org.junit.Assert.assertEquals("aim_read.lt5", TouchAim.readReason(4))
        org.junit.Assert.assertEquals("aim_read.5_20", TouchAim.readReason(5))
        org.junit.Assert.assertEquals("aim_read.20_50", TouchAim.readReason(49))
        org.junit.Assert.assertEquals("aim_read.ge50", TouchAim.readReason(50))
        listOf(0L, 7L, 30L, 900L).forEach { assertTrue(Regex("^[a-z0-9_.:-]{1,48}$").matches(TouchAim.readReason(it))) }
    }
}
