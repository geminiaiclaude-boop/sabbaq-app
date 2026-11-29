package app.sabbaq.admin

import app.sabbaq.ui.EditableZone
import app.sabbaq.ui.map.GeoPoint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Audit 20 (payments, codes, zones, control): the parts that run without a phone. */
class AuditReport20Test {
    private fun req(id: Long) = AdminPayments.AdminRequest(id, "d$id", "n$id", null, "SA", 1, 1000, "SAR", 0, "R$id", null, "pending", null, "")
    private fun page(vararg ids: Long) = AdminPayments.RequestsPage(ids.map(::req), ids.size, false)

    // ---- §8.2–§8.5 payments

    @Test fun s8_2_the_warning_signs_are_read_from_the_page() {
        val r = AdminPayments.parseAdminRequests("""[{"id":7,"driver_id":"x","reference":"123456","status":"pending","similar_ref":2,
            "driver_rejected_30d":3,"driver_blocked":true,"same_receipt":1,"internal_note":"Rajhi"}]""").single()
        assertEquals(2, r.similarRef); assertEquals(3, r.rejected30d); assertTrue(r.blocked); assertEquals(1, r.sameReceipt)
        assertEquals("Rajhi", r.internalNote); assertTrue(r.warned)
        // A page from a server before 0145 has none of them, and nothing warns.
        assertFalse(AdminPayments.parseAdminRequests("""[{"id":8,"reference":"1","status":"pending"}]""").single().warned)
    }

    @Test fun s8_4_the_reconciliation_is_read_per_currency() {
        val r = AdminPayments.parseReconcile("""[{"currency":"JOD","today":2750,"yesterday":0,"week":5500,"today_count":1,"week_count":2}]""").single()
        assertEquals(2750L, r.today); assertEquals(5500L, r.week); assertEquals(2, r.weekCount)
    }

    @Test fun s8_5_the_country_is_sent_always_so_the_signed_form_answers() {
        val src = File("src/main/java/app/sabbaq/admin/AdminPayments.kt").readText()
        assertTrue(src.substringAfter("fun requestsPage(").substringBefore("mapCatching").contains("put(\"p_country\", country)"))
    }

    // ---- U-04 the payments holder

    @Test fun u04_a_review_removes_its_row_and_a_second_tap_is_never_sent() = runBlocking {
        var sent = 0
        val s = AdminPaymentsState({ _, _, _, _ -> Result.success(page(1, 2)) }, { _, _, _, _ -> sent++; Result.success(null) }, { _, _ -> Result.success(null) })
        s.load()
        assertNull(s.review(1, true, null, null).getOrNull())
        assertEquals(listOf(2L), s.state.value.rows.map { it.id })
        assertEquals("already_reviewed", s.review(1, true, null, null).getOrNull())
        assertEquals(1, sent)
    }

    @Test fun u04_a_page_for_filters_no_longer_shown_is_dropped() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val s = AdminPaymentsState({ status, _, _, _ ->
            if (status == "pending") { gate.await(); Result.success(page(9)) } else Result.success(page(3))
        }, { _, _, _, _ -> Result.success(null) }, { _, _ -> Result.success(null) })
        val old = async { s.load() }
        yield()
        s.filter(status = "approved")
        gate.complete(Unit)
        old.await()
        assertTrue("the old page is not shown", s.state.value.rows.none { it.id == 9L })
        s.load()
        assertEquals(listOf(3L), s.state.value.rows.map { it.id })
    }

    @Test fun u04_one_sensitive_action_at_a_time() = runBlocking {
        val g = AdminActionGate()
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = async { g.run { inside.complete(Unit); release.await() } }
        inside.await()
        assertTrue(g.busy.value)
        assertFalse("a second tap is refused", g.run { })
        release.complete(Unit)
        assertTrue(first.await())
        assertFalse(g.busy.value)
    }

    // ---- §8.6 / §8.7 codes

    @Test fun s8_6_batches_and_the_low_level_are_read() {
        val b = AdminRepository.parseCodeBatches("""{"batches":[{"batch":"ramadan","created":"2026-11-01T10:00:00Z","days":30,"total":100,
            "used":40,"available":55,"revoked":5,"expires_at":"2027-01-01T00:00:00Z"}],"low_stock":60,"low":[{"days":30,"available":55}]}""")
        val x = b.batches.single()
        assertEquals("ramadan", x.batch); assertEquals(40, x.used); assertNotNull(x.expiresAt)
        assertEquals(60, b.lowStock); assertEquals(listOf(30 to 55), b.low)
        assertNull(AdminRepository.parseCodeBatches("""{"batches":[],"low_stock":null,"low":[]}""").lowStock)
    }

    @Test fun s8_7_an_end_is_only_one_of_the_offered_lengths() = runBlocking {
        assertTrue(AdminRepository.generateCodes(10, 30, null, expiresInDays = 45).isFailure)
    }

    // ---- U-02.2 / §8.9–§8.12 zones

    private fun z(name: String, lat: Double, lng: Double, d: Double = 0.01) =
        EditableZone(name, true, listOf(GeoPoint(lat, lng), GeoPoint(lat, lng + d), GeoPoint(lat + d, lng + d), GeoPoint(lat + d, lng)))

    @Test fun u02_each_error_points_to_its_zone() {
        val bad = """{"name":"Bow","points":[[24.70,46.60],[24.72,46.62],[24.70,46.62],[24.72,46.60]]}"""
        val good = """{"name":"Ok","points":[[24.70,46.60],[24.70,46.62],[24.72,46.62],[24.72,46.60]]}"""
        val c = AdminZoneGeometry.check("[$good,$bad]", "SA", ar = false)
        assertEquals(listOf(1), c.errorAt)
        assertEquals(setOf(1), c.badZones)
    }

    @Test fun s8_11_a_point_and_a_name_are_tried_on_the_draft() {
        val zones = listOf(z("Airport", 24.95, 46.70), z("Olaya", 24.70, 46.68).copy(aliases = listOf("العليا")))
        assertEquals(Pair(24.955, 46.705), AdminZoneTools.parsePoint("٢٤٫955، 46.705"))
        assertEquals(listOf(0), AdminZoneTools.zonesAt(24.955, 46.705, zones))
        assertTrue(AdminZoneTools.zonesAt(21.5, 39.2, zones).isEmpty())
        assertEquals(listOf(1), AdminZoneTools.zonesNamed("حي العليا، الرياض", zones))
        assertTrue("a part of a word is no name", AdminZoneTools.zonesNamed("Olayan Group", zones).isEmpty())
        assertNull(AdminZoneTools.parsePoint("no point here"))
    }

    @Test fun s8_12_geojson_round_trip_keeps_the_zone_and_cuts_large_outlines() {
        val zones = listOf(z("Airport", 24.95, 46.70).copy(city = "riyadh", category = "airport", id = "a1"))
        val back = AdminZoneTools.importGeoJson(AdminZoneTools.exportGeoJson(zones), emptyList(), listOf("airport", "other"))!!
        val r = back.zones.single()
        assertEquals("Airport", r.name); assertEquals("airport", r.category)
        assertEquals(zones.single().points, r.points)
        // A polygon of 400 corners in GeoJSON order [lng, lat], closed, becomes one zone of 100 at most.
        val ring = (0..400).joinToString(",") { i -> val a = 2 * Math.PI * (i % 400) / 400; "[${46.6 + 0.01 * Math.cos(a)},${24.7 + 0.01 * Math.sin(a)}]" }
        val big = AdminZoneTools.importGeoJson("""{"type":"Polygon","coordinates":[[$ring]]}""", emptyList(), listOf("other"))!!
        assertTrue(big.zones.single().points.size <= app.sabbaq.core.engine.zones.ZoneCorners.MAX)
        assertTrue(big.zones.single().points.all { it.latitude in 24.68..24.72 && it.longitude in 46.58..46.62 })
        assertNull("not GeoJSON", AdminZoneTools.importGeoJson("[1,2]", emptyList(), emptyList()))
        assertEquals(1, AdminZoneTools.importGeoJson("""{"type":"Feature","geometry":{"type":"Point","coordinates":[1,2]}}""", emptyList(), emptyList())!!.skipped)
    }

    @Test fun a14_the_tabs_written_by_the_administration_read_back_on_the_phones() {
        val custom = listOf(app.sabbaq.core.engine.zones.SharedZones.Category("malls", "مولات", "Malls"))
        assertEquals(custom, app.sabbaq.core.engine.zones.SharedZones.customCategories(AdminZones.writeCategories(custom).toString()))
    }

    @Test fun s8_10_kept_policies_are_read() {
        val k = AdminZones.parseHistory("""[{"id":4,"saved_at":"2026-11-27T10:00:00Z","by":"a@b.c","version":12,"sa":16,"jo":3,"sa_on":true,"jo_on":false}]""").single()
        assertEquals(4L, k.id); assertEquals(12, k.version); assertTrue(k.saOn); assertFalse(k.joOn)
    }

    // ---- §8.14 / §8.15 control

    @Test fun s8_14_actions_are_grouped_and_a_detail_is_shown_whole() {
        assertEquals(AdminControl.ActionGroup.ZONES, AdminControl.actionGroup("set_global_zones"))
        assertEquals(AdminControl.ActionGroup.FINANCE, AdminControl.actionGroup("payment_refunded"))
        assertEquals(AdminControl.ActionGroup.ENGINE, AdminControl.actionGroup("engine_policy_guard"))
        assertEquals(AdminControl.ActionGroup.SECURITY, AdminControl.actionGroup("block_account"))
        val long = "x".repeat(300)
        val full = AdminControl.detailFull(kotlinx.serialization.json.Json.parseToJsonElement("""{"a":"$long","b":{"c":1}}"""))
        assertTrue(full.contains(long)); assertTrue(full.contains("b:\n  c: 1"))
    }

    @Test fun s8_14_every_new_action_has_words() {
        for (a in listOf("zone_policy_rollback", "geocode_forget", "geocode_forget_driver", "geocode_purge_phones")) {
            assertFalse(a, AdminControl.actionLabel(a) == a)
        }
    }

    @Test fun s8_15_the_payments_role_lists_its_new_functions() {
        val m = File("../supabase/migrations/0145_audit_report20.sql").readText()
        for (fn in listOf("admin_payments_reconcile", "admin_code_batches", "admin_export_batch")) {
            assertTrue(fn, fn in app.sabbaq.ui.admin.AdminRoles.FUNCTIONS.getValue(app.sabbaq.ui.admin.AdminRoles.PAYMENTS))
            assertTrue(fn, "('payments', '$fn')" in m)
        }
    }

    // ---- U-03 exports

    @Test fun u03_every_export_goes_through_the_shared_file() {
        for (f in listOf("AdminDriversSection.kt", "AdminControlCards.kt", "AdminCodesSection.kt")) {
            val src = File("src/main/java/app/sabbaq/ui/admin/$f").readText()
            assertTrue(f, "rememberAdminExport(session)" in src)
            assertFalse("$f still keeps its own picker", "CreateDocument(\"text/csv\")" in src)
        }
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("\${applicationId}.exports") && manifest.contains("@xml/export_paths"))
        assertTrue(File("src/main/res/xml/export_paths.xml").readText().contains("path=\"exports/\""))
    }

    // ---- D-03

    @Test fun d03_one_source_for_currency_and_tabs() {
        assertFalse("private fun currencyLabel" in File("src/main/java/app/sabbaq/ui/admin/AdminPaymentsCard.kt").readText())
        assertTrue(AdminZoneText.CATEGORIES === app.sabbaq.core.engine.zones.SharedZones.CATEGORIES)
    }
}
