// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import android.inputmethodservice.InputMethodService;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;

/** An editor can own suggestions and still accept explicit keyboard gestures. */
final class EditorPolicy {
    private EditorPolicy() {}

    static boolean editable(EditorInfo info) {
        if(info==null || (info.inputType & InputType.TYPE_MASK_CLASS)!=InputType.TYPE_CLASS_TEXT ||
                (info.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)!=0)return false;
        switch(info.inputType & InputType.TYPE_MASK_VARIATION) {
            case InputType.TYPE_TEXT_VARIATION_NORMAL:
            case InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE:
            case InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE:
            case InputType.TYPE_TEXT_VARIATION_URI:
            case InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT:
            case InputType.TYPE_TEXT_VARIATION_FILTER:
            case InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT:
                return true;
            default:
                return false;
        }
    }

    // Search boxes may be URI, filter or plain text with NO_SUGGESTIONS.
    // Always check the current editor, including on delayed gesture callbacks.
    static boolean interactive(InputMethodService ime) {
        return ime!=null && editable(ime.getCurrentInputEditorInfo()) && !InputMode.simple()
                && !SegmentStrip.isInlineEditorActive() && !WordOffer.capturing() && !Tutorial.active();
    }

    // A separate allowlist for automatic predictions and touch evidence.
    static boolean predictions(EditorInfo e) {
        if (!editable(e) ||
                (e.inputType & (InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE)) != 0)
            return false;
        int variation = e.inputType & InputType.TYPE_MASK_VARIATION;
        return variation == InputType.TYPE_TEXT_VARIATION_NORMAL ||
            variation == InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE ||
            variation == InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE;
    }
}
