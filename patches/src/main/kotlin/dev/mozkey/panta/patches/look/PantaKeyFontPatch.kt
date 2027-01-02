package dev.mozkey.panta.patches.look

import com.akshaykadam.pixelboard.patches.gboard.shared.addHelperMethodIfMissing
import com.akshaykadam.pixelboard.patches.shared.Constants.COMPATIBILITY_GBOARD
import com.akshaykadam.pixelboard.patches.shared.Constants.PANTA_FULL_RELEASES
import com.akshaykadam.pixelboard.patches.shared.addInstructions
import com.akshaykadam.pixelboard.patches.shared.bytecodePatch
import com.android.tools.smali.dexlib2.AccessFlags
import dev.mozkey.panta.patches.extension.pantaExtensionCarrierPatch

private const val VIEW_TYPE = "Landroid/view/View;"
private const val TYPEFACE_TYPE = "Landroid/graphics/Typeface;"
private const val PICK_REF = "Ldev/mozkey/bridge/KeyFont;->pick($VIEW_TYPE$TYPEFACE_TYPE)$TYPEFACE_TYPE"
private const val ON_KEY_REF = "Ldev/mozkey/bridge/KeyFont;->onKey($VIEW_TYPE)V"

/** A key; the small letters at its edge are ordinary text views in it. */
internal const val KEY_VIEW = "Lcom/google/android/libraries/inputmethod/widgets/SoftKeyView;"

/**
 * The text views Gboard shows letters on the keyboard with. Their names are kept in Gboard; the first is
 * the base of the one on the keys (AutoCenterScaleTextView), whose own setTypeface calls its.
 */
internal val LETTER_VIEWS = listOf(
    "Lcom/google/android/libraries/inputmethod/widgets/text/TransformationTextView;",
    "Lcom/google/android/apps/inputmethod/libs/japanese/keyboard/widget/HorizontalCompressionTextView;",
)

/**
 * Each of them gets a setTypeface that asks for the user's font. TextView calls it from its constructor
 * (the font of the layout file) and Gboard for its theme's, so that no other font is ever seen.
 */
internal val pantaKeyFontPatch = bytecodePatch(
    description = "Show the keyboard's letters in the user's own font.",
) {
    compatibleWith(COMPATIBILITY_GBOARD)
    dependsOn(pantaExtensionCarrierPatch)

    execute {
        LETTER_VIEWS.forEach { name ->
            val view = mutableClassDefByOrNull { it.type == name }
            if (view == null) {
                check(packageMetadata.versionName !in PANTA_FULL_RELEASES) { "Gboard's text view $name not found" }
                return@forEach
            }
            check(view.methods.none { it.name == "setTypeface" && it.parameterTypes == listOf(TYPEFACE_TYPE) }) {
                "$name sets its font itself"
            }
            view.addHelperMethodIfMissing(
                name = "setTypeface",
                parameterTypes = listOf(TYPEFACE_TYPE),
                returnType = "V",
                accessFlags = AccessFlags.PUBLIC.value,
                registerCount = 2,
                body = """
                    invoke-static {p0, p1}, $PICK_REF
                    move-result-object p1
                    invoke-super {p0, p1}, ${view.superclass}->setTypeface($TYPEFACE_TYPE)V
                    return-void
                """,
            )
        }
        val onMeasure = mutableClassDefByOrNull { it.type == KEY_VIEW }?.methods?.firstOrNull {
            it.name == "onMeasure" && it.parameterTypes == listOf("I", "I") && it.implementation != null
        }
        if (onMeasure == null) {
            check(packageMetadata.versionName !in PANTA_FULL_RELEASES) { "Gboard's key view is not measured by itself" }
            return@execute
        }
        onMeasure.addInstructions(0, "invoke-static/range {p0 .. p0}, $ON_KEY_REF")
    }
}
