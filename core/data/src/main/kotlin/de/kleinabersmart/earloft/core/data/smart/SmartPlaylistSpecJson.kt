package de.kleinabersmart.earloft.core.data.smart

import de.kleinabersmart.earloft.core.model.AgeMode
import de.kleinabersmart.earloft.core.model.InclusionOperator
import de.kleinabersmart.earloft.core.model.SmartMatchMode
import de.kleinabersmart.earloft.core.model.SmartPlaylistRule
import de.kleinabersmart.earloft.core.model.SmartPlaylistSort
import de.kleinabersmart.earloft.core.model.SmartPlaylistSpec
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * The stored form of a [SmartPlaylistSpec] (`smart_playlists.specJson`, also in the backup). Written as a plain JSON tree, so that
 * a rule of a newer version (an unknown `type`, or a known one with values this version doesn't know) is read as
 * [SmartPlaylistRule.Unknown] and written back unchanged instead of being dropped. An unknown order or combination falls back to
 * the default.
 */
object SmartPlaylistSpecJson {

    fun encode(spec: SmartPlaylistSpec): String = buildJsonObject {
        put(VERSION, maxOf(spec.version, SmartPlaylistSpec.VERSION))
        put(MATCH, spec.matchMode.name)
        put(SORT, spec.sort.name)
        spec.limit?.let { put(LIMIT, it) }
        putJsonArray(RULES) { spec.rules.forEach { add(encode(it)) } }
    }.toString()

    /** `null` if [json] is not a spec at all (damaged); single rules that can't be read are kept as unknown. */
    fun decode(json: String): SmartPlaylistSpec? {
        val root = try {
            Json.parseToJsonElement(json) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: return null
        return SmartPlaylistSpec(
            version = root.int(VERSION) ?: SmartPlaylistSpec.VERSION,
            matchMode = root.enum<SmartMatchMode>(MATCH) ?: SmartMatchMode.ALL,
            rules = (root[RULES] as? JsonArray).orEmpty().mapNotNull { element -> (element as? JsonObject)?.let(::decodeRule) },
            sort = root.enum<SmartPlaylistSort>(SORT) ?: SmartPlaylistSort.TITLE,
            limit = root.int(LIMIT)?.takeIf { it > 0 },
        )
    }

    private fun encode(rule: SmartPlaylistRule): JsonElement = when (rule) {
        is SmartPlaylistRule.Unknown -> Json.parseToJsonElement(rule.raw)
        else -> buildJsonObject {
            when (rule) {
                is SmartPlaylistRule.Genre -> {
                    put(TYPE, GENRE)
                    put(OPERATOR, rule.operator.name)
                    putJsonArray(KEYS) { rule.genreKeys.forEach { add(JsonPrimitive(it)) } }
                    putJsonArray(LABELS) { rule.labels.forEach { add(JsonPrimitive(it)) } }
                }
                is SmartPlaylistRule.Artist -> {
                    put(TYPE, ARTIST)
                    put(OPERATOR, rule.operator.name)
                    putJsonArray(NAMES) { rule.normNames.forEach { add(JsonPrimitive(it)) } }
                    putJsonArray(LABELS) { rule.labels.forEach { add(JsonPrimitive(it)) } }
                }
                is SmartPlaylistRule.Year -> {
                    put(TYPE, YEAR)
                    rule.from?.let { put(FROM, it) }
                    rule.to?.let { put(TO, it) }
                }
                is SmartPlaylistRule.Favorite -> {
                    put(TYPE, FAVORITE)
                    put(VALUE, rule.isFavorite)
                }
                is SmartPlaylistRule.LastPlayed -> {
                    put(TYPE, LAST_PLAYED)
                    put(MODE, rule.mode.name)
                    put(DAYS, rule.days)
                }
                is SmartPlaylistRule.PlayCount -> {
                    put(TYPE, PLAY_COUNT)
                    rule.min?.let { put(MIN, it) }
                    rule.max?.let { put(MAX, it) }
                }
                is SmartPlaylistRule.DateAdded -> {
                    put(TYPE, DATE_ADDED)
                    put(MODE, rule.mode.name)
                    put(DAYS, rule.days)
                }
            }
        }
    }

    private fun decodeRule(json: JsonObject): SmartPlaylistRule {
        val type = json.string(TYPE).orEmpty()
        val known: SmartPlaylistRule? = when (type) {
            GENRE -> json.enum<InclusionOperator>(OPERATOR)?.let { SmartPlaylistRule.Genre(it, json.strings(KEYS), json.strings(LABELS)) }
            ARTIST -> json.enum<InclusionOperator>(OPERATOR)?.let { SmartPlaylistRule.Artist(it, json.strings(NAMES), json.strings(LABELS)) }
            YEAR -> SmartPlaylistRule.Year(json.int(FROM), json.int(TO))
            FAVORITE -> json.boolean(VALUE)?.let { SmartPlaylistRule.Favorite(it) }
            LAST_PLAYED -> days(json) { mode, days -> SmartPlaylistRule.LastPlayed(mode, days) }
            PLAY_COUNT -> SmartPlaylistRule.PlayCount(json.int(MIN), json.int(MAX))
            DATE_ADDED -> days(json) { mode, days -> SmartPlaylistRule.DateAdded(mode, days) }
            else -> null
        }
        return known ?: SmartPlaylistRule.Unknown(type, json.toString())
    }

    private inline fun days(json: JsonObject, rule: (AgeMode, Int) -> SmartPlaylistRule): SmartPlaylistRule? {
        val mode = json.enum<AgeMode>(MODE) ?: return null
        val days = json.int(DAYS) ?: return null
        return rule(mode, days)
    }

    private fun JsonObject.primitive(key: String): JsonPrimitive? = (get(key) as? JsonPrimitive)?.takeUnless { it is JsonNull }

    private fun JsonObject.string(key: String): String? = primitive(key)?.takeIf { it.isString }?.contentOrNull

    private fun JsonObject.int(key: String): Int? = primitive(key)?.takeUnless { it.isString }?.intOrNull

    private fun JsonObject.boolean(key: String): Boolean? = primitive(key)?.takeUnless { it.isString }?.booleanOrNull

    private inline fun <reified T : Enum<T>> JsonObject.enum(key: String): T? =
        string(key)?.let { name -> enumValues<T>().firstOrNull { it.name == name } }

    private fun JsonObject.strings(key: String): List<String> =
        (get(key) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }

    private const val VERSION = "version"
    private const val MATCH = "match"
    private const val SORT = "sort"
    private const val LIMIT = "limit"
    private const val RULES = "rules"
    private const val TYPE = "type"
    private const val OPERATOR = "op"
    private const val KEYS = "keys"
    private const val NAMES = "names"
    private const val LABELS = "labels"
    private const val FROM = "from"
    private const val TO = "to"
    private const val VALUE = "value"
    private const val MODE = "mode"
    private const val DAYS = "days"
    private const val MIN = "min"
    private const val MAX = "max"
    private const val GENRE = "genre"
    private const val ARTIST = "artist"
    private const val YEAR = "year"
    private const val FAVORITE = "favorite"
    private const val LAST_PLAYED = "lastPlayed"
    private const val PLAY_COUNT = "playCount"
    private const val DATE_ADDED = "dateAdded"
}
