package de.kleinabersmart.earloft.core.data.smart

import de.kleinabersmart.earloft.core.model.AgeMode
import de.kleinabersmart.earloft.core.model.InclusionOperator
import de.kleinabersmart.earloft.core.model.SmartMatchMode
import de.kleinabersmart.earloft.core.model.SmartPlaylistRule
import de.kleinabersmart.earloft.core.model.SmartPlaylistSort
import de.kleinabersmart.earloft.core.model.SmartPlaylistSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartPlaylistSpecJsonTest {

    @Test
    fun `every rule, order and limit survive a round trip`() {
        val spec = SmartPlaylistSpec(
            matchMode = SmartMatchMode.ANY,
            rules = listOf(
                SmartPlaylistRule.Genre(InclusionOperator.IS, listOf("rock", "indie"), listOf("Rock", "Indie")),
                SmartPlaylistRule.Artist(InclusionOperator.IS_NOT, listOf("die ärzte"), listOf("Die Ärzte")),
                SmartPlaylistRule.Year(1990, null),
                SmartPlaylistRule.Year(null, 1999),
                SmartPlaylistRule.Favorite(false),
                SmartPlaylistRule.LastPlayed(AgeMode.OLDER_THAN_DAYS, 90),
                SmartPlaylistRule.PlayCount(null, 0),
                SmartPlaylistRule.DateAdded(AgeMode.WITHIN_DAYS, 14),
            ),
            sort = SmartPlaylistSort.LAST_PLAYED_ASC,
            limit = 100,
        )
        assertEquals(spec, SmartPlaylistSpecJson.decode(SmartPlaylistSpecJson.encode(spec)))
        SmartPlaylistSort.entries.forEach { sort ->
            assertEquals(sort, SmartPlaylistSpecJson.decode(SmartPlaylistSpecJson.encode(SmartPlaylistSpec(sort = sort)))!!.sort)
        }
    }

    @Test
    fun `a rule of a newer version is kept as it was and written back unchanged`() {
        val json = """{"version":2,"match":"ALL","sort":"TITLE","rules":[""" +
            """{"type":"mood","value":"calm","weight":0.5},""" +
            """{"type":"favorite","value":true},""" +
            """{"type":"lastPlayed","mode":"BETWEEN_DAYS","days":3,"until":9}]}"""

        val spec = SmartPlaylistSpecJson.decode(json)!!

        assertEquals(2, spec.version)
        assertEquals(listOf(SmartPlaylistRule.Favorite(true)), spec.knownRules)
        assertTrue(spec.hasUnknownRules)
        val unknown = spec.rules.filterIsInstance<SmartPlaylistRule.Unknown>()
        assertEquals(listOf("mood", "lastPlayed"), unknown.map { it.type })
        // Saving again (e.g. after renaming) loses nothing, also not the newer version number.
        val again = SmartPlaylistSpecJson.decode(SmartPlaylistSpecJson.encode(spec))!!
        assertEquals(spec, again)
        assertTrue(SmartPlaylistSpecJson.encode(spec).contains(""""weight":0.5"""))
        assertTrue(SmartPlaylistSpecJson.encode(spec).contains(""""version":2"""))
    }

    @Test
    fun `an unknown order or combination falls back to the default, damaged JSON is no spec`() {
        val spec = SmartPlaylistSpecJson.decode("""{"match":"SOME","sort":"BY_MOOD","limit":0,"rules":[]}""")!!
        assertEquals(SmartMatchMode.ALL, spec.matchMode)
        assertEquals(SmartPlaylistSort.TITLE, spec.sort)
        assertNull(spec.limit)
        assertNull(SmartPlaylistSpecJson.decode("not json"))
        assertNull(SmartPlaylistSpecJson.decode("[1, 2]"))
    }

    @Test
    fun `completeness, history and download follow the rules`() {
        assertFalse(SmartPlaylistSpec().isComplete)
        assertTrue(SmartPlaylistSpec(limit = 50).isComplete)
        assertFalse(SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.Unknown("mood", "{}"))).isComplete)
        assertTrue(SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.Favorite(true))).isComplete)

        assertFalse(SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.Favorite(true))).usesHistory)
        assertTrue(SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.PlayCount(1, null))).usesHistory)
        assertTrue(SmartPlaylistSpec(sort = SmartPlaylistSort.MOST_PLAYED).usesHistory)

        assertFalse(SmartPlaylistSpec(sort = SmartPlaylistSort.RANDOM).canDownload)
        assertTrue(SmartPlaylistSpec(sort = SmartPlaylistSort.LAST_PLAYED_ASC).canDownload)
    }
}
