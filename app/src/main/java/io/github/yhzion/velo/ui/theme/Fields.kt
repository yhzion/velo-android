package io.github.yhzion.velo.ui.theme

import androidx.compose.runtime.getValue
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow

/**
 * What a screen reader calls a text field: its [label], else its [placeholder], null when it has
 * neither. The label drawn above the field and the placeholder drawn in it are separate nodes
 * that vanish (the placeholder, once text is typed) or are not part of the input's node, so the
 * input carries the name itself.
 */
fun fieldDescription(label: String?, placeholder: String): String? =
    if (labelNamesField(label)) label else placeholder.takeIf { it.isNotEmpty() }

/**
 * Whether [label] names the field. An empty label shows no words, only an empty line above the
 * field, so it names nothing: the placeholder then names the field, and the drawn placeholder is
 * left out of the tree ([fieldDescription]) so that it is read once.
 */
fun labelNamesField(label: String?): Boolean = !label.isNullOrEmpty()

/**
 * A one-line text field (Controls and Overlays boards): a glass pill with an even rim on the
 * surface it is on, an optional [label] above it, an [icon] before the text and a [placeholder]
 * while it is empty. [trailing] sits at its end, inside the pill. While it has the keys its rim is
 * the chrome accent, twice as wide. [help] under it says what to type; an [error] takes its place
 * in the red and turns the rim red. With [errorAsLabel] an [error] takes the label's place above the
 * field, in the red, and nothing is said under the field: the reason stays in view above a keyboard,
 * and a screen reader gets it with the field. [enabled] false keeps what is typed, in the disabled colour, and
 * takes no input. [mono] sets the text in the monospace face, for an address or a path. [tagPrefix] names the
 * parts for tests: `<prefix>-field` (the whole), `-input` (the pill, or where the text is typed when an icon or
 * a control shares the pill, as the boards' input), `-help`, `-error`, and `-caption:<its text>` for what is drawn
 * above the field.
 */
@Composable
fun VeloTextField(
    value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier,
    placeholder: String = "", label: String? = null, error: String? = null, icon: Painter? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default, keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailing: (@Composable () -> Unit)? = null,
    /** How the text is drawn: a password's field hides it ([androidx.compose.ui.text.input.PasswordVisualTransformation]). */
    visualTransformation: VisualTransformation = VisualTransformation.None,
    help: String? = null, mono: Boolean = false, tagPrefix: String? = null,
    /** The pill's least height, and the room between the [icon] and the text. */
    minHeight: Dp = VeloTheme.sizes.field, iconGap: Dp = VeloTheme.space.s8,
    /** On the text's own box, between the icon and [trailing]. */
    inputModifier: Modifier = Modifier,
    /** Whether [trailing]'s touch target takes a cell inset from the gap and the end padding. */
    trailingUsesInsets: Boolean = false,
    /** A shorter visual hint in a narrow field. The full placeholder remains the spoken name. */
    compactHint: String? = null,
    /** An [error] takes the label's place above the field, in the red: nothing is said under the field. */
    errorAsLabel: Boolean = false,
    /** False: the field takes no input, and its text is drawn in the disabled colour. */
    enabled: Boolean = true,
) = FieldFrame(value.isEmpty(), modifier, placeholder, label, error, icon, trailing, help, mono, tagPrefix, minHeight, iconGap, inputModifier, trailingUsesInsets, compactHint, errorAsLabel, enabled) { style, brush, interaction, semantic, decoration ->
    BasicTextField(
        value, onValueChange, semantic, enabled = enabled, singleLine = true, textStyle = style, cursorBrush = brush,
        keyboardOptions = keyboardOptions, keyboardActions = keyboardActions, visualTransformation = visualTransformation,
        interactionSource = interaction, decorationBox = decoration,
    )
}

/** The palette's state-based editor uses the same field, decoration and focus ring. */
@Composable
internal fun VeloTextField(
    state: TextFieldState, changes: InputTransformation, modifier: Modifier, placeholder: String,
    icon: Painter, tagPrefix: String, onKeyboardAction: KeyboardActionHandler,
) = FieldFrame(state.text.isEmpty(), modifier, placeholder, null, null, icon, null, null, false, tagPrefix,
    VeloTheme.sizes.field, VeloTheme.space.s8, Modifier) { style, brush, interaction, semantic, decoration ->
    BasicTextField(
        state, semantic, lineLimits = TextFieldLineLimits.SingleLine, textStyle = style, cursorBrush = brush,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go), onKeyboardAction = onKeyboardAction,
        inputTransformation = changes, interactionSource = interaction, decorator = { decoration(it) },
    )
}

/**
 * [VeloTextField] for a text that also keeps its selection: a field that opens with its text selected, so that typing
 * replaces it (the rename dialogs), holds the [TextFieldValue] itself.
 */
@Composable
fun VeloTextField(
    value: TextFieldValue, onValueChange: (TextFieldValue) -> Unit, modifier: Modifier = Modifier,
    placeholder: String = "", label: String? = null, error: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default, keyboardActions: KeyboardActions = KeyboardActions.Default,
    help: String? = null, mono: Boolean = false, tagPrefix: String? = null,
) = FieldFrame(value.text.isEmpty(), modifier, placeholder, label, error, null, null, help, mono, tagPrefix, VeloTheme.sizes.field, VeloTheme.space.s8, Modifier) { style, brush, interaction, semantic, decoration ->
    BasicTextField(
        value, onValueChange, semantic, singleLine = true, textStyle = style, cursorBrush = brush,
        keyboardOptions = keyboardOptions, keyboardActions = keyboardActions, interactionSource = interaction, decorationBox = decoration,
    )
}

/**
 * What [VeloTextField] draws around the text input [input] it is given: the label above, the glass pill with its rim, the
 * placeholder while the field is [empty], and the help or error under it. [input] receives the text style, the cursor,
 * the interaction source the rim follows, the semantics modifier and the decoration box of the pill.
 */
@Composable
private fun FieldFrame(
    empty: Boolean, modifier: Modifier, placeholder: String, label: String?, error: String?, icon: Painter?, trailing: (@Composable () -> Unit)?,
    help: String?, mono: Boolean, tagPrefix: String?, minHeight: Dp, iconGap: Dp, inputModifier: Modifier,
    trailingUsesInsets: Boolean = false, compactHint: String? = null, errorAsLabel: Boolean = false, enabled: Boolean = true,
    input: @Composable (TextStyle, Brush, MutableInteractionSource, Modifier, @Composable (@Composable () -> Unit) -> Unit) -> Unit,
) {
    val c = VeloTheme.surface
    val type = VeloTheme.type
    val description = fieldDescription(label, placeholder)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val focusColor = c.fieldFocus
    val ring = when {
        error != null -> c.danger
        focused -> focusColor
        else -> null
    }
    val textStyle = if (mono) monoAt(15f) else type.body
    fun Modifier.part(name: String) = if (tagPrefix != null) testTag("$tagPrefix-$name") else this
    Column(modifier.part("field"), verticalArrangement = Arrangement.spacedBy(VeloTheme.space.s6)) {
        // The input says the label itself ([fieldDescription]): drawn text only, so it is not read twice, and a test
        // finds it by a tag that says what was drawn. A reason that stands in its place is said once, when it appears
        // or changes. As the input's `error` value TalkBack said it again after every letter typed (#1260).
        if (label != null) {
            val reason = error.takeIf { errorAsLabel }
            val said = reason ?: label
            Text(
                said, Modifier.padding(start = VeloTheme.space.s4).clearAndSetSemantics {
                    if (tagPrefix != null) testTag = "$tagPrefix-caption:$said"
                    if (reason != null) {
                        text = AnnotatedString(reason)
                        liveRegion = LiveRegionMode.Polite
                    }
                },
                style = type.caption, color = if (errorAsLabel and (error != null)) c.dangerText else c.secondary,
            )
        }
        input(
            textStyle.copy(color = if (enabled) c.onGlass else c.disabled), SolidColor(focusColor), interaction,
            Modifier.fillMaxWidth().semantics {
                description?.let { contentDescription = it }
                // Read with the field whenever the person comes back to it.
                if (errorAsLabel) error?.let { stateDescription = it }
            },
        ) { field ->
            val bare = icon == null && trailing == null
            val trailingOutset = if (trailingUsesInsets) VeloTheme.sizes.cellInset else 0.dp
            Row(Modifier.then(if (bare) Modifier.part("input") else Modifier).heightIn(min = minHeight).glassControl(Capsule, ring = ring)
                .padding(start = VeloTheme.space.s18, end = if (trailing != null) VeloTheme.space.s6 - trailingOutset else VeloTheme.space.s18),
                verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) {
                    Icon(icon, null, Modifier.size(VeloTheme.space.s20), tint = c.placeholder)
                    Spacer(Modifier.width(iconGap))
                }
                Box(Modifier.weight(1f).then(if (bare) Modifier else Modifier.part("input")).then(inputModifier), contentAlignment = Alignment.CenterStart) {
                    // Without a label the placeholder is the input's name, which the input already says.
                    if (empty) {
                        val hint = if (!labelNamesField(label)) Modifier.clearAndSetSemantics {} else Modifier
                        if (compactHint == null) Text(placeholder, hint, style = textStyle, color = c.placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        else BoxWithConstraints(hint) {
                            val width = rememberTextMeasurer().measure(placeholder, textStyle, softWrap = false).size.width
                            Text(if (width <= constraints.maxWidth) placeholder else compactHint,
                                style = textStyle, color = c.placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    field()
                }
                if (trailing != null) {
                    Spacer(Modifier.width(VeloTheme.space.s8 - trailingOutset))
                    trailing()
                }
            }
        }
        val said = error != null && !errorAsLabel
        val note = if (said) error else help
        if (note != null) Text(
            note,
            Modifier.fillMaxWidth().part(if (said) "error" else "help").padding(horizontal = VeloTheme.medium(if (said) 6.dp else 4.dp))
                .then(if (said) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
            style = type.caption.paragraph(1.45.em), color = if (said) c.dangerText else c.secondary,
        )
    }
}

/** The least height of a [SearchField]: the Sidebar board's filter is 52 high, and a touch target at least. */
internal val searchFieldHeight: Dp
    @Composable @ReadOnlyComposable get() = VeloTheme.sizes.searchFieldHeight

/**
 * The search field of a list, as on the Duo: a glass capsule with a magnifier and "Search".
 * It floats at the bottom of the list it filters; the list scrolls under it. With text in it,
 * an X at its end clears it.
 */
@Composable
fun SearchField(
    query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier, placeholder: String = "Search",
    inputModifier: Modifier = Modifier, compactHint: String? = null,
) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    // The Sidebar board's filter: 52 high, the magnifier 12 before the text.
    VeloTextField(
        query, onQueryChange, modifier, placeholder = placeholder, icon = rememberVectorPainter(Icons.Default.Search),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        minHeight = searchFieldHeight, iconGap = VeloTheme.space.s12, inputModifier = inputModifier,
        // Give the X its insets as well: the field takes taps outside the button's own box (#940).
        trailingUsesInsets = true, compactHint = compactHint,
        trailing = if (query.isEmpty()) null else {
            {
                Box(Modifier.size(s.field).clip(Capsule).clickable(role = Role.Button) { onQueryChange("") }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Close, "Clear search", Modifier.size(s.iconSmall), tint = c.secondary)
                }
            }
        },
    )
}
