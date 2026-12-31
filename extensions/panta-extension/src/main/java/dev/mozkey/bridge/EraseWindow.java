// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import android.view.inputmethod.InputConnection;

/** A bounded view of an ordinary text field, used only while dragging. */
final class EraseWindow {
    // A real empty field is a valid restoration target. Never confuse it
    // with an invalid response or an active selection.
    private static final EraseWindow INVALID=new EraseWindow("","",-1);
    final String left, right;
    final int cursor; // -1 if an older editor did not provide a document offset.

    private EraseWindow(String left,String right,int cursor) {
        this.left=left;
        this.right=right;
        this.cursor=cursor;
    }

    static EraseWindow read(InputConnection ic) {
        if(android.os.Build.VERSION.SDK_INT>=31) {
            try {
                EraseWindow w=Api31.read(ic);
                if(w!=null)return w==INVALID?null:w;
            } catch(AbstractMethodError | UnsupportedOperationException unsupported) {
                // Compatibility wrapper over an old editor.
            }
        }
        CharSequence selected=ic.getSelectedText(0);
        if(selected!=null && selected.length()!=0)return null;
        CharSequence left=ic.getTextBeforeCursor(PhraseBreaks.WINDOW,0);
        CharSequence right=ic.getTextAfterCursor(PhraseBreaks.AFTER,0);
        if(left==null || right==null || left.length()>PhraseBreaks.WINDOW ||
                right.length()>PhraseBreaks.AFTER)return null;
        return new EraseWindow(left.toString(),right.toString(),-1);
    }

    private static final class Api31 {
        static EraseWindow read(InputConnection ic) {
            android.view.inputmethod.SurroundingText s=ic.getSurroundingText(
                    PhraseBreaks.WINDOW,PhraseBreaks.AFTER,0);
            if(s==null)return null;
            int n=s.getSelectionStart(), len=s.getText().length(), offset=s.getOffset();
            // A non-null but unsuitable reply (especially a selection) must
            // not be retried with a less informative legacy call.
            if(n!=s.getSelectionEnd() || n<0 || n>len || offset>Integer.MAX_VALUE-n)
                return INVALID;
            // Some editors supply a larger window than requested. Keep only
            // the bounded parts needed for the gesture, never the whole field.
            CharSequence text=s.getText();
            String left=text.subSequence(Math.max(0,n-PhraseBreaks.WINDOW),n).toString();
            String right=text.subSequence(n,n+Math.min(len-n,PhraseBreaks.AFTER)).toString();
            return new EraseWindow(left,right,offset<0?-1:offset+n);
        }
    }
}
