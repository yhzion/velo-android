package io.github.yhzion.velo.core

import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * A state's text as the core writes it, for the tests of [StateAccumulator]. The decoder reads the scalar group as
 * a whole and refuses a patch that leaves one scalar out, so each new scalar had to be written into eight test
 * files by hand: a merge left one of them without a new field, and CI's unit tests failed on it after a
 * twelve-minute run (#873). Both builders walk [UiState]'s descriptor, so every fixture carries each field the state
 * has, in the descriptor's order, from the day the field is added.
 */
internal object ScalarFixtures {
    private val fields = UiState.serializer().descriptor

    /** The fields that are each a group of their own: a patch carries them without the scalars. */
    private val groups = setOf("sessions", "windows", "blocks")

    /** The scalars: every field of the descriptor but the groups. [scalars]' `without` may name only one of these. */
    private val scalarNames = (0 until fields.elementsCount).map(fields::getElementName).toSet() - groups

    /**
     * A patch of the scalar group: every scalar but [without], complete otherwise. A field [values] give nothing
     * takes what its type allows: null when it can be null, false for a boolean, 0 for a counter and "" for a
     * string that cannot be null.
     */
    fun scalars(values: Map<String, Any?> = emptyMap(), without: String? = null): String {
        // A name that is not a scalar of the state would leave out nothing: a misspelling, or a group's name.
        // It is refused as an unknown key of [values] is at the end of [write].
        if (without != null && without !in scalarNames)
            error("ScalarFixtures leaves no scalar named \"$without\" out: the state has no such scalar")
        return write(values, leftOut = groups + listOfNotNull(without))
    }

    /** A whole state: the scalar group and the other groups, which [values] give or which are empty. */
    fun state(values: Map<String, Any?> = emptyMap()): String = write(values, leftOut = emptySet())

    private fun write(values: Map<String, Any?>, leftOut: Set<String>): String {
        val written = HashSet<String>()
        val text = buildJsonObject {
            for (i in 0 until fields.elementsCount) {
                val name = fields.getElementName(i)
                if (name in leftOut) continue
                put(name, if (values.containsKey(name)) json(values.getValue(name)) else empty(fields.getElementDescriptor(i)))
                written += name
            }
        }.toString()
        // A value whose field is not in the text would be dropped without a word: its name is misspelt, or this
        // builder leaves the field out.
        for (name in values.keys - written) error("ScalarFixtures writes no field named \"$name\" in this text")
        return text
    }

    /** What a fixture says of a field its test gives no value for: the least its type holds, or null when it can be null. */
    private fun empty(field: SerialDescriptor): JsonElement = when {
        field.isNullable -> JsonNull
        field.kind == StructureKind.LIST -> buildJsonArray { }
        field.kind == StructureKind.MAP -> buildJsonObject { }
        field.kind == PrimitiveKind.BOOLEAN -> JsonPrimitive(false)
        field.kind == PrimitiveKind.LONG || field.kind == PrimitiveKind.INT -> JsonPrimitive(0)
        field.kind == PrimitiveKind.STRING -> JsonPrimitive("")
        else -> error("ScalarFixtures has no empty value for a field of kind ${field.kind}")
    }

    /** A value a test gives, as JSON: null, a string, a boolean or a whole number as it is, a [JsonElement] as written. */
    private fun json(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Long -> JsonPrimitive(value)
        is Int -> JsonPrimitive(value)
        else -> error("ScalarFixtures writes no value of ${value::class.simpleName}")
    }
}

class ScalarFixturesTest {
    private val fields = UiState.serializer().descriptor

    /** The names of the fields of a text [ScalarFixtures] wrote, in their order. */
    private fun names(text: String): List<String> = Json.parseToJsonElement(text).jsonObject.keys.toList()

    /** Whether the decoder lets a patch carry [field] on its own. One scalar alone is an incomplete group, and is refused. */
    private fun travelsAlone(field: Map.Entry<String, JsonElement>): Boolean {
        val stream = StateAccumulator { }
        checkNotNull(stream.accept(1, true, ScalarFixtures.state()))
        return stream.accept(2, false, JsonObject(mapOf(field.key to field.value)).toString()) != null
    }

    @Test fun aFixtureHoldsEveryFieldOfTheStateInTheDescriptorsOrderAndItsScalarsAreOneWholeGroup() {
        val everyField = (0 until fields.elementsCount).map(fields::getElementName)
        val full = Json.parseToJsonElement(ScalarFixtures.state()).jsonObject
        assertEquals(everyField, full.keys.toList())
        // A patch of the scalars holds the fields the decoder reads together: every field it does not let travel alone.
        val alone = full.entries.filter(::travelsAlone).map { it.key }.toSet()
        assertEquals(everyField - alone, names(ScalarFixtures.scalars()))
        // The decoder takes the whole state, and then the scalars as one group that replaces what the whole state said.
        val stream = StateAccumulator { error("unexpected resync") }
        assertEquals("", checkNotNull(stream.accept(1, true, ScalarFixtures.state())).state.status)
        val patched = checkNotNull(stream.accept(2, false, ScalarFixtures.scalars(mapOf("status" to "connected"))))
        assertEquals("connected", patched.state.status)
    }

    @Test fun aNameThatIsNoScalarOfTheStateCannotBeLeftOut() {
        // A misspelt scalar, or a group's name, in `without` would leave out nothing: the fixture would be a
        // complete scalar group. Both are refused, as an unknown key of `values` is.
        val misspelt = assertThrows(IllegalStateException::class.java) { ScalarFixtures.scalars(without = "balanceNoticeID") }
        assertEquals("""ScalarFixtures leaves no scalar named "balanceNoticeID" out: the state has no such scalar""", misspelt.message)
        val group = assertThrows(IllegalStateException::class.java) { ScalarFixtures.scalars(without = "blocks") }
        assertEquals("""ScalarFixtures leaves no scalar named "blocks" out: the state has no such scalar""", group.message)
    }
}
