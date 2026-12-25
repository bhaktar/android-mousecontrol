package de.robin.wlantouchpad

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var touchpad: TouchpadView
    private lateinit var menuOverlay: FrameLayout
    private lateinit var connection: Connection
    private var connectDialog: AlertDialog? = null
    private var connected = false
    private var lastBack = 0L
    private val releaseActions = mutableListOf<() -> Unit>()
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        connection = Connection(::showState)
        val root = FrameLayout(this)
        root.addView(buildMainScreen(), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        menuOverlay = buildMenu()
        root.addView(menuOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        val host = prefs.getString("host", "").orEmpty()
        val code = prefs.getString("code", "").orEmpty()
        if (host.isNotEmpty() && code.length == Protocol.CODE_LENGTH) connection.connect(host, code)
        else openConnectDialog()
    }

    override fun onStop() {
        releaseAll()
        connection.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        connectDialog?.dismiss()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val now = System.currentTimeMillis()
        when {
            menuOverlay.visibility == View.VISIBLE -> menuOverlay.visibility = View.GONE
            now - lastBack < 2_000 -> {
                @Suppress("DEPRECATION")
                super.onBackPressed()
            }
            else -> {
                lastBack = now
                Toast.makeText(this, "Zum Beenden noch einmal „Zurück“", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ---- Hauptbildschirm ----

    private fun buildMainScreen(): View {
        status = TextView(this).apply {
            textSize = 15f
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 2
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener { openConnectDialog() }
        }
        val more = TextView(this).apply {
            text = "⋮"
            textSize = 28f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            contentDescription = "Menü"
            setOnClickListener {
                releaseAll()
                menuOverlay.visibility = View.VISIBLE
            }
        }
        val bar = LinearLayout(this).apply {
            addView(status, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(more, LinearLayout.LayoutParams(dp(56), MATCH_PARENT))
        }

        touchpad = TouchpadView(this).apply {
            speed = prefs.getFloat("speed", 1.5f)
            listener = object : TouchpadView.Listener {
                override fun onMove(dx: Int, dy: Int) = connection.move(dx, dy)
                override fun onButton(button: Int, down: Boolean) = connection.button(button, down)
                override fun onScroll(v: Int, h: Int) = connection.scroll(v, h)
            }
        }

        val buttons = LinearLayout(this).apply {
            isMotionEventSplittingEnabled = true
            for ((label, button) in listOf("Links" to 1, "Rechts" to 2)) {
                val view = holdButton(label) { down -> connection.button(button, down) }
                addView(view, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
            }
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isMotionEventSplittingEnabled = true // Taste halten und gleichzeitig wischen
            setPadding(dp(4), 0, dp(4), dp(8))
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)))
            addView(touchpad, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { setMargins(dp(4), 0, dp(4), dp(8)) })
            addView(buttons, LinearLayout.LayoutParams(MATCH_PARENT, dp(96)))
        }
    }

    /** Taste, die Drücken und Loslassen einzeln meldet. */
    @SuppressLint("ClickableViewAccessibility")
    private fun holdButton(label: String, onChange: (Boolean) -> Unit): TextView {
        val shape = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(BUTTON)
        }
        val view = TextView(this).apply {
            text = label
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = shape
        }
        var pressed = false
        fun change(down: Boolean) {
            if (pressed == down) return
            pressed = down
            shape.setColor(if (down) BUTTON_PRESSED else BUTTON)
            onChange(down)
        }
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> change(true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> change(false)
            }
            true
        }
        releaseActions += { change(false) }
        return view
    }

    private fun releaseAll() {
        touchpad.cancelGesture()
        releaseActions.forEach { it() }
    }

    private fun showState(state: ConnState, host: String) {
        connected = state == ConnState.CONNECTED
        val (text, color) = when (state) {
            ConnState.DISCONNECTED -> "Getrennt – hier tippen zum Verbinden" to "#AAB2BB"
            ConnState.CONNECTING -> "Verbinde mit $host …" to "#FFC857"
            ConnState.CONNECTED -> "Verbunden mit $host" to "#5DD39E"
            ConnState.UNREACHABLE -> "PC $host nicht erreichbar" to "#FF7B72"
            ConnState.WRONG_CODE -> "Falscher Code – hier tippen" to "#FF7B72"
            ConnState.BLOCKED -> "Vom PC vorübergehend abgewiesen, neuer Versuch folgt …" to "#FF7B72"
            ConnState.LOST -> "Verbindung verloren, verbinde neu …" to "#FF7B72"
        }
        status.text = "●  $text"
        status.setTextColor(Color.parseColor(color))
        if (connected) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // ---- Drei-Punkte-Menü ----

    private fun buildMenu(): FrameLayout {
        val volumeRow = LinearLayout(this)
        for ((label, action) in listOf("Leiser" to 2, "Stumm" to 3, "Lauter" to 1)) {
            val repeat = object : Runnable {
                override fun run() {
                    connection.volume(action)
                    if (action != 3) volumeRow.postDelayed(this, 150)
                }
            }
            val view = holdButton(label) { down ->
                volumeRow.removeCallbacks(repeat)
                if (down) {
                    connection.volume(action)
                    if (action != 3) volumeRow.postDelayed(repeat, 400)
                }
            }
            view.textSize = 15f
            volumeRow.addView(view, LinearLayout.LayoutParams(0, dp(56), 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        }

        val speedLabel = caption("")
        fun showSpeed() {
            speedLabel.text = String.format(Locale.GERMANY, "Zeigergeschwindigkeit: %.1f×", touchpad.speed)
        }
        showSpeed()
        val slider = SeekBar(this).apply {
            max = 25 // 0,5 bis 3,0 in Zehnteln
            progress = Math.round(touchpad.speed * 10) - 5
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    touchpad.speed = (value + 5) / 10f
                    showSpeed()
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) {
                    prefs.edit().putFloat("speed", touchpad.speed).apply()
                }
            })
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true // Tippen zwischen die Elemente schließt das Menü nicht
            elevation = dp(8).toFloat()
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#262C33"))
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            addView(caption("Lautstärke am PC"))
            addView(volumeRow)
            addView(speedLabel)
            addView(slider)
            addView(menuEntry("Verbinden …") { openConnectDialog() })
            addView(menuEntry("Trennen") { connection.disconnect() })
        }
        val scroll = ScrollView(this).apply { addView(panel) }

        return FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#66000000"))
            setOnClickListener { visibility = View.GONE } // fängt alles neben dem Menü ab
            addView(scroll, FrameLayout.LayoutParams(dp(300), WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                setMargins(dp(8), dp(48), dp(8), dp(8))
            })
        }
    }

    private fun caption(value: String) = TextView(this).apply {
        text = value
        textSize = 14f
        setTextColor(Color.parseColor("#AAB2BB"))
        setPadding(dp(3), dp(8), 0, dp(8))
    }

    private fun menuEntry(label: String, action: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 16f
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(48)
        setTextColor(Color.WHITE)
        setPadding(dp(3), 0, 0, 0)
        setOnClickListener {
            menuOverlay.visibility = View.GONE
            action()
        }
    }

    // ---- Verbinden ----

    private fun openConnectDialog() {
        if (connectDialog?.isShowing == true) return
        val hostField = EditText(this).apply {
            hint = "IP-Adresse des PCs"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(prefs.getString("host", ""))
        }
        val codeField = EditText(this).apply {
            hint = "Kopplungscode, z. B. ABCD-2345"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(prefs.getString("code", ""))
        }
        val searchState = caption("")
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val again = Button(this).apply { text = "Erneut suchen" }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(caption("Starte „WLAN Touchpad“ auf dem PC. Dort werden IP-Adresse und Code angezeigt. Handy und PC müssen im selben WLAN sein."))
            addView(searchState)
            addView(results)
            addView(again)
            addView(hostField)
            addView(codeField)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Mit PC verbinden")
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton("Verbinden", null)
            .setNegativeButton("Abbrechen", null)
            .create()
        connectDialog = dialog

        fun search() {
            again.isEnabled = false
            results.removeAllViews()
            searchState.text = "Suche läuft …"
            Discovery.search(this) { found ->
                if (!dialog.isShowing) return@search
                again.isEnabled = true
                searchState.text = if (found.isEmpty()) "Kein PC gefunden. Du kannst die IP-Adresse eintippen."
                else "Gefunden – antippen zum Auswählen:"
                for (pc in found) {
                    results.addView(Button(this).apply {
                        text = "${pc.name} (${pc.ip})"
                        isAllCaps = false
                        setOnClickListener {
                            hostField.setText(pc.ip)
                            codeField.requestFocus()
                        }
                    })
                }
                if (found.size == 1 && hostField.text.isBlank()) hostField.setText(found[0].ip)
            }
        }
        again.setOnClickListener { search() }

        dialog.show()
        // Eigener Klick-Handler, damit der Dialog bei falscher Eingabe offen bleibt.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val host = hostField.text.toString().trim()
            val code = Protocol.normalizeCode(codeField.text.toString())
            when {
                host.isEmpty() -> hostField.error = "Bitte IP-Adresse eingeben"
                code.length != Protocol.CODE_LENGTH -> codeField.error = "Der Code hat 8 Zeichen"
                else -> {
                    prefs.edit().putString("host", host).putString("code", code).apply()
                    dialog.dismiss()
                    connection.connect(host, code)
                }
            }
        }
        search()
    }

    private fun dp(value: Int) = Math.round(value * resources.displayMetrics.density)

    private companion object {
        val BUTTON = Color.parseColor("#2B323A")
        val BUTTON_PRESSED = Color.parseColor("#0078D7")
    }
}
