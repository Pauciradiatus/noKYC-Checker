package de.nokyc.checker.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.method.DigitsKeyListener
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

object Colors {
    const val BG = 0xFF14161B.toInt()
    const val CARD = 0xFF1F232B.toInt()
    const val FIELD = 0xFF2A2F39.toInt()
    const val LINE = 0xFF3A404C.toInt()
    const val TEXT = 0xFFF1F3F6.toInt()
    const val DIM = 0xFFA6AEBB.toInt()
    const val ACCENT = 0xFFF7931A.toInt()
    const val ON_ACCENT = 0xFF1B1206.toInt()
    const val GOOD = 0xFF6FCF97.toInt()
    const val BAD = 0xFFFF8A80.toInt()
}

/** Kleine Bausteine für die Oberfläche; bewusst ohne weitere Bibliotheken. */
class Ui(val c: Context) {
    fun dp(v: Int): Int = Math.round(v * c.resources.displayMetrics.density)

    fun shape(color: Int, radius: Int = 14, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun ripple(color: Int, radius: Int, stroke: Int? = null) =
        RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape(color, radius, stroke), null)

    fun params(top: Int = 0, width: Int = MATCH_PARENT) = LinearLayout.LayoutParams(width, WRAP_CONTENT).apply { topMargin = dp(top) }

    fun column(padding: Int = 0) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
    }

    fun row() = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun card(parent: ViewGroup, title: String? = null): LinearLayout {
        val v = column(16).apply { background = shape(Colors.CARD) }
        if (title != null) v.addView(text(title, 17, Colors.TEXT, bold = true))
        parent.addView(v, params(12))
        return v
    }

    fun text(s: String, size: Int = 15, color: Int = Colors.TEXT, bold: Boolean = false) = TextView(c).apply {
        text = s
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setLineSpacing(0f, 1.12f)
    }

    fun hint(s: String) = text(s, 13, Colors.DIM)

    fun button(s: String, primary: Boolean = false, onClick: () -> Unit) = text(s, 15, if (primary) Colors.ON_ACCENT else Colors.TEXT, true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(16), dp(10), dp(16), dp(10))
        background = if (primary) ripple(Colors.ACCENT, 12) else ripple(Colors.FIELD, 12, Colors.LINE)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    fun switch(label: String, on: Boolean, help: String? = null, onChange: (Boolean) -> Unit): View {
        val box = column()
        box.addView(Switch(c).apply {
            text = label
            textSize = 15f
            setTextColor(Colors.TEXT)
            minHeight = dp(48)
            isChecked = on
            setOnCheckedChangeListener { _, v -> onChange(v) }
        }, params())
        if (help != null) box.addView(hint(help), params())
        return box
    }

    enum class Kind { TEXT, NUMBER, PASSWORD, MULTILINE, EMAIL }

    fun field(label: String, value: String, kind: Kind = Kind.TEXT, placeholder: String = "", onChange: (String) -> Unit): View {
        val box = column()
        val caption = hint(label)
        val e = EditText(c).apply {
            id = View.generateViewId()
            setText(value)
            hint = placeholder
            textSize = 16f
            setTextColor(Colors.TEXT)
            setHintTextColor(0xFF7E8795.toInt())
            background = shape(Colors.FIELD, 10, Colors.LINE)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minHeight = dp(48)
            when (kind) {
                Kind.TEXT -> inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                Kind.EMAIL -> inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                Kind.PASSWORD -> inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                Kind.MULTILINE -> inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                Kind.NUMBER -> {
                    keyListener = DigitsKeyListener.getInstance("0123456789.,-")
                    setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED)
                }
            }
            isSaveEnabled = false
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun afterTextChanged(s: Editable?) = onChange(s.toString())
            })
        }
        caption.labelFor = e.id
        box.addView(caption, params())
        box.addView(e, params(4))
        return box
    }

    /** Zwei gleich breite Elemente nebeneinander. */
    fun pair(a: View, b: View) = row().apply {
        gravity = Gravity.TOP
        addView(a, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        addView(b, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
    }

    fun chip(label: String, on: Boolean, onChange: (Boolean) -> Unit) = TextView(c).apply {
        var state = on
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        minHeight = dp(44)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        isClickable = true
        isFocusable = true
        fun paint() {
            background = if (state) ripple(Colors.ACCENT, 22) else ripple(Colors.FIELD, 22, Colors.LINE)
            setTextColor(if (state) Colors.ON_ACCENT else Colors.TEXT)
            contentDescription = label + if (state) ", ausgewählt" else ", nicht ausgewählt"
        }
        paint()
        setOnClickListener { state = !state; paint(); onChange(state) }
    }
}

/** Ordnet Kinder in Zeilen an und bricht um, wenn der Platz nicht reicht. */
class FlowLayout(context: Context, private val gap: Int) : ViewGroup(context) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = View.MeasureSpec.getSize(widthSpec)
        setMeasuredDimension(width, place(width, false))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { place(r - l, true) }

    private fun place(width: Int, layout: Boolean): Int {
        var x = 0
        var y = 0
        var h = 0
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (!layout) v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            if (x > 0 && x + v.measuredWidth > width) { x = 0; y += h + gap; h = 0 }
            if (layout) v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
            x += v.measuredWidth + gap
            h = maxOf(h, v.measuredHeight)
        }
        return y + h
    }
}
