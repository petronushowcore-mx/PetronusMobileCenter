package mcc.app.ui.screens

import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

/** Use EditText for password privacy controls. Return a wipeable array and clear the field. */
class VaultPw {
    init { synchronized(live) { live.add(this) } }
    internal var view: EditText? = null
    var onChange: () -> Unit = {}
    /** Caller must wipe the returned CharArray with VaultGate.wipe. */
    fun take(): CharArray {
        val e = view?.text ?: return CharArray(0)
        val a = CharArray(e.length); e.getChars(0, e.length, a, 0)
        e.clear()
        return a
    }
    fun clear() { view?.text?.clear() }

    companion object {
        /** Inject synthetic passwords in app tests only. */
        internal val live: MutableSet<VaultPw> = java.util.Collections.newSetFromMap(java.util.WeakHashMap())
        internal fun liveViews(): List<EditText> = synchronized(live) { live.mapNotNull { it.view } }
        const val INPUT_TYPE = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        const val IME = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        const val AUTOFILL = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS

        fun configure(e: EditText, hint: String) {
            e.isSingleLine = true
            e.inputType = INPUT_TYPE
            e.imeOptions = e.imeOptions or IME
            e.importantForAutofill = AUTOFILL
            e.setAutofillHints(*emptyArray<String>())
            e.isLongClickable = false                      // Disable the clipboard menu.
            e.setTextIsSelectable(false)
            e.customSelectionActionModeCallback = NoActions
            e.customInsertionActionModeCallback = NoActions
            e.hint = hint
        }
    }

    private object NoActions : android.view.ActionMode.Callback {
        override fun onCreateActionMode(m: android.view.ActionMode?, menu: android.view.Menu?) = false
        override fun onPrepareActionMode(m: android.view.ActionMode?, menu: android.view.Menu?) = false
        override fun onActionItemClicked(m: android.view.ActionMode?, item: android.view.MenuItem?) = false
        override fun onDestroyActionMode(m: android.view.ActionMode?) {}
    }
}

@Composable
fun VaultPasswordField(pw: VaultPw, hint: String, modifier: Modifier = Modifier) {
    val w = remember { object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { pw.onChange() }
        override fun afterTextChanged(s: android.text.Editable?) {}
    } }
    AndroidView(factory = { ctx -> EditText(ctx).also { VaultPw.configure(it, hint); it.addTextChangedListener(w); pw.view = it } },
        modifier = modifier, update = { pw.view = it }, onRelease = { it.text?.clear(); pw.view = null })
}
