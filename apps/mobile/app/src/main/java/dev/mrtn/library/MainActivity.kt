// La app de Android (docs/mobile.md): una WebView que abre la interfaz que sirve el server, la
// misma de la web (cada deploy la actualiza sin reinstalar). Lo nativo es poco: las direcciones del
// server (varias del mismo server, se usa la que responde), el botón atrás, las barras del sistema
// con el color del tema, pantalla completa en los lectores y elegir archivos para subir libros.
//
// La interfaz habla con la app por `LibraryApp.postMessage(json)` (lib/shell.ts), que solo existe
// en los orígenes de las direcciones guardadas (addWebMessageListener), y la app con la interfaz
// llamando a `window.__libraryBack()`.
package dev.mrtn.library

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import kotlin.concurrent.thread

/** `Manifest.permission.ACCESS_LOCAL_NETWORK` (aparece recién en el SDK 37). */
private const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

class MainActivity : ComponentActivity() {
    private lateinit var root: View
    private lateinit var web: WebView
    private lateinit var setup: ScrollView
    private lateinit var listLabel: TextView
    private lateinit var list: LinearLayout
    private lateinit var inputLabel: TextView
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var add: Button
    private lateinit var connect: Button

    /** Las direcciones guardadas, la preferida primero. */
    private var servers: List<String> = emptyList()
    /** El origen cargado en la WebView (null: todavía ninguno). */
    private var server: String? = null
    private var immersive = false
    /** El fondo del tema de la interfaz (null: todavía ninguno, va el de brand.json). */
    private var themeBg: Int? = null
    /** La última carga del server falló (atrás no vuelve a la página de error). */
    private var failed = false
    /** Hay una búsqueda de dirección en curso (no se larga otra encima). */
    private var busy = false
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private val main = Handler(Looper.getMainLooper())
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    private val pickFiles = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        val uris = if (r.resultCode != RESULT_OK || data == null) null
        else data.clipData?.let { c -> Array(c.itemCount) { c.getItemAt(it).uri } }
            ?: data.data?.let { arrayOf(it) }
        fileCallback?.onReceiveValue(uris)
        fileCallback = null
    }

    /** Qué hacer después de pedir el permiso de red local (se reintenta lo mismo). */
    private var afterNetwork: (() -> Unit)? = null
    private val askNetwork = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val then = afterNetwork ?: return@registerForActivityResult
        afterNetwork = null
        // Android tarda un momento en abrirle la red local al proceso después de darle el permiso.
        if (granted) main.postDelayed(then, 1000) else then()
    }

    /** Recién dado el permiso de red local: unos intentos más, porque puede tardar en aplicarse. */
    private fun retryAfterGrant(attempt: Int) = attempt in 1..3 && !needsLocalNetwork()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        setContentView(R.layout.activity_main)
        root = findViewById(R.id.root)
        web = findViewById(R.id.web)
        setup = findViewById(R.id.setup)
        listLabel = findViewById(R.id.list_label)
        list = findViewById(R.id.list)
        inputLabel = findViewById(R.id.input_label)
        input = findViewById(R.id.server)
        status = findViewById(R.id.status)
        add = findViewById(R.id.add)
        connect = findViewById(R.id.connect)

        // Las barras del sistema (y el teclado) no tapan nada: la interfaz queda dentro y el
        // espacio de las barras toma el color del tema (applyBg).
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }
        themeBg = getSharedPreferences("library", MODE_PRIVATE).getInt("bg", 0).takeIf { it != 0 }
        themeBg?.let { applyBg(it) }

        setupWebView()
        add.setOnClickListener { addAddress() }
        connect.setOnClickListener { connectBest() }
        input.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_GO) addAddress()
            true
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = back()
        })

        servers = Server.list(this)
        val restored = savedInstanceState?.getString("server")?.takeIf { it in servers }
        when {
            servers.isEmpty() -> showSetup(null)
            restored != null && web.restoreState(savedInstanceState) != null -> attach(restored, load = false)
            else -> connectBest()
        }
        watchNetwork()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
        server?.let { outState.putString("server", it) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            allowFileAccess = false
            allowContentAccess = false
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = "$userAgentString LibraryApp/${BuildConfig.VERSION_NAME}"
        }
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val url = req.url
                if (url.scheme == "blob" || url.scheme == "data" || url.scheme == "about") return false
                if (Server.origin(url.toString()) == server) return false
                // Lo que no es el server (la fuente de un manga, Open Library...) se abre afuera.
                if (req.isForMainFrame) openOutside(url)
                return req.isForMainFrame
            }

            override fun onReceivedError(view: WebView, req: WebResourceRequest, err: WebResourceError) {
                if (!req.isForMainFrame) return
                failed = true
                // Esa dirección no anda (otra red): se prueba con las demás antes de avisar.
                val others = servers.filter { it != server }
                if (others.isEmpty() || busy) showSetup(getString(R.string.load_error, server ?: ""))
                else pickAndAttach(others, keepRoute = true)
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = cb
                val intent = params.createIntent().apply {
                    if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    // Los libros (.epub, .mobi, .fb2...) no tienen un tipo MIME que Android conozca
                    // siempre: cualquier archivo, y el server rechaza lo que no sirve.
                    type = "*/*"
                }
                return try {
                    pickFiles.launch(intent)
                    true
                } catch (_: ActivityNotFoundException) {
                    fileCallback = null
                    false
                }
            }
        }
    }

    /** El puente a la interfaz, para los orígenes de todas las direcciones guardadas. */
    private var bridgeFor: Set<String> = emptySet()
    private fun bridge() {
        val origins = servers.toSet()
        if (origins == bridgeFor || origins.isEmpty() || !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        if (bridgeFor.isNotEmpty()) WebViewCompat.removeWebMessageListener(web, "LibraryApp")
        WebViewCompat.addWebMessageListener(web, "LibraryApp", origins) { _, msg, _, isMainFrame, _ ->
            if (isMainFrame) msg.data?.let { onMessage(it) }
        }
        bridgeFor = origins
    }

    /** Abre esa dirección en la WebView. Con `keepRoute`, en la misma pantalla en que estaba. */
    private fun attach(origin: String, load: Boolean, keepRoute: Boolean = false) {
        bridge()
        val route = if (keepRoute) web.url?.let { Uri.parse(it).fragment }?.let { "#$it" } ?: "" else ""
        server = origin
        if (load) failed = false
        hideSetup()
        if (load) web.loadUrl("$origin/$route")
    }

    /** La preferida si responde, si no otra; si ninguna responde, la pantalla del server. */
    private fun connectBest() {
        if (servers.isEmpty()) return showSetup(null)
        pickAndAttach(servers, keepRoute = false)
    }

    /** `attempt`: 0 la primera vez; desde 1, reintentos después de pedir el permiso de red local. */
    private fun pickAndAttach(candidates: List<String>, keepRoute: Boolean, attempt: Int = 0) {
        busy = true
        setBusy(true)
        thread {
            val found = Server.pick(candidates)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                setBusy(false)
                when {
                    found != null -> attach(found, load = true, keepRoute = keepRoute)
                    attempt == 0 && needsLocalNetwork() -> askLocalNetwork { pickAndAttach(candidates, keepRoute, attempt = 1) }
                    retryAfterGrant(attempt) -> main.postDelayed({ pickAndAttach(candidates, keepRoute, attempt + 1) }, 1500)
                    else -> showSetup(getString(R.string.none_answer))
                }
            }
        }
    }

    /** Cuando cambia la red (casa ↔ datos), se vuelve a elegir: la preferida si ahora responde,
     *  u otra si la actual dejó de andar. Solo con más de una dirección y la interfaz abierta. */
    private fun watchNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val recheck = Runnable { recheck() }
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                main.removeCallbacks(recheck)
                main.postDelayed(recheck, 1500)
            }
        }
        try {
            cm.registerDefaultNetworkCallback(cb)
            netCallback = cb
        } catch (_: Exception) {}
    }

    private fun recheck() {
        val current = server ?: return
        if (servers.size < 2 || busy || setup.visibility == View.VISIBLE) return
        busy = true
        thread {
            val best = Server.pick(servers)
            runOnUiThread {
                busy = false
                if (isFinishing || isDestroyed || setup.visibility == View.VISIBLE) return@runOnUiThread
                if (best != null && best != current && server == current) attach(best, load = true, keepRoute = true)
            }
        }
    }

    private fun onMessage(raw: String) {
        val m = try { JSONObject(raw) } catch (_: Exception) { return }
        when (m.optString("t")) {
            "theme" -> parseColor(m.optString("bg"))?.let { c ->
                themeBg = c
                if (setup.visibility != View.VISIBLE) applyBg(c)
                getSharedPreferences("library", MODE_PRIVATE).edit().putInt("bg", c).apply()
            }
            "immersive" -> readerMode(m.optBoolean("on"))
            "server" -> showSetup(null)
        }
    }

    private fun parseColor(s: String): Int? = try {
        if (s.startsWith("#")) Color.parseColor(s) else null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** El color de fondo del tema detrás de las barras, con los íconos claros u oscuros según haga falta. */
    private fun applyBg(color: Int) {
        val c = ColorUtils.setAlphaComponent(color, 255)
        root.setBackgroundColor(c)
        web.setBackgroundColor(c)
        val light = ColorUtils.calculateLuminance(c) > 0.5
        WindowInsetsControllerCompat(window, root).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }

    /** Los lectores: sin barras del sistema (vuelven deslizando desde el borde) y la pantalla prendida. */
    private fun readerMode(on: Boolean) {
        if (on == immersive) return
        immersive = on
        val ctl = WindowCompat.getInsetsController(window, root)
        if (on) {
            ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctl.hide(WindowInsetsCompat.Type.systemBars())
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            ctl.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // ---- La pantalla del server ----

    /** La primera vez, desde Ajustes ("Direcciones del server") o si ninguna dirección anda. */
    private fun showSetup(error: String?) {
        readerMode(false)
        setup.visibility = View.VISIBLE
        web.visibility = View.INVISIBLE
        // Los colores de brand.json, no los del tema.
        applyBg(ContextCompat.getColor(this, R.color.brand_bg))
        renderList()
        setStatus(error, isError = error != null)
        setBusy(false)
    }

    private fun hideSetup() {
        setup.visibility = View.GONE
        web.visibility = View.VISIBLE
        applyBg(themeBg ?: ContextCompat.getColor(this, R.color.brand_bg))
    }

    private fun setStatus(text: String?, isError: Boolean = false) {
        status.text = text ?: getString(if (servers.isEmpty()) R.string.setup_help else R.string.setup_help_more)
        status.setTextColor(ContextCompat.getColor(this, if (isError) R.color.error else R.color.muted))
    }

    private fun setBusy(on: Boolean) {
        add.isEnabled = !on
        connect.isEnabled = !on
        val first = servers.isEmpty()
        add.setText(if (on && first) R.string.setup_checking else if (first) R.string.setup_connect else R.string.setup_add)
        connect.setText(if (on && !first) R.string.setup_checking else R.string.setup_connect)
    }

    /** Las direcciones guardadas: la preferida (y la que está en uso) marcadas, "Usar primero" y "Quitar". */
    private fun renderList() {
        list.removeAllViews()
        val has = servers.isNotEmpty()
        listLabel.visibility = if (has) View.VISIBLE else View.GONE
        list.visibility = if (has) View.VISIBLE else View.GONE
        connect.visibility = if (has) View.VISIBLE else View.GONE
        inputLabel.setText(if (has) R.string.setup_label_more else R.string.setup_label)
        servers.forEachIndexed { i, addr ->
            if (i > 0) list.addView(View(this).apply {
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.line))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
            })
            list.addView(row(i, addr))
        }
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun row(i: Int, addr: String): View {
        val color = { id: Int -> ContextCompat.getColor(this, id) }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(14), dp(6), dp(4), dp(6))
        }
        val text = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        text.addView(TextView(this).apply {
            this.text = addr
            setTextColor(color(R.color.text))
            textSize = 15f
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        })
        val tags = listOfNotNull(
            if (i == 0 && servers.size > 1) getString(R.string.preferred) else null,
            if (addr == server && !failed) getString(R.string.in_use) else null,
        )
        if (tags.isNotEmpty()) text.addView(TextView(this).apply {
            this.text = tags.joinToString(" · ")
            setTextColor(color(R.color.muted))
            textSize = 12f
        })
        row.addView(text)
        fun action(label: String, desc: String, onClick: () -> Unit) = TextView(this).apply {
            this.text = label
            contentDescription = desc
            setTextColor(color(R.color.label))
            textSize = 13f
            gravity = Gravity.CENTER
            minHeight = dp(44)
            minWidth = dp(44)
            setPadding(dp(10), 0, dp(10), 0)
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.row)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        if (i > 0) row.addView(action(getString(R.string.make_preferred), getString(R.string.make_preferred)) {
            servers = listOf(addr) + servers.filter { it != addr }
            Server.save(this, servers)
            renderList()
            setStatus(null)
        })
        row.addView(action("✕", getString(R.string.remove_desc, addr)) {
            servers = servers.filter { it != addr }
            Server.save(this, servers)
            bridge()
            if (addr == server) {
                server = null
                failed = true
            }
            renderList()
            setStatus(null)
            setBusy(false)
        })
        return row
    }

    /** Comprueba lo escrito y lo agrega a la lista. La primera vez (o sin ninguna andando) conecta. */
    private fun addAddress(attempt: Int = 0) {
        val text = input.text.toString()
        if (text.isBlank()) return setStatus(getString(R.string.setup_empty), isError = true)
        val known = Server.candidates(text).firstOrNull { it in servers }
        if (known != null && text.contains("://")) return setStatus(getString(R.string.setup_exists), isError = true)
        setBusy(true)
        setStatus(null)
        thread {
            val found = Server.find(text)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                setBusy(false)
                when {
                    found == null && attempt == 0 && needsLocalNetwork() -> askLocalNetwork { addAddress(attempt = 1) }
                    found == null && retryAfterGrant(attempt) -> {
                        setBusy(true)
                        main.postDelayed({ addAddress(attempt + 1) }, 1500)
                    }
                    found == null -> setStatus(getString(R.string.setup_not_found), isError = true)
                    found in servers -> setStatus(getString(R.string.setup_exists), isError = true)
                    else -> {
                        servers = servers + found
                        Server.save(this, servers)
                        input.setText("")
                        hideKeyboard()
                        if (server == null || failed) attach(found, load = true)
                        else {
                            bridge()
                            renderList()
                            setStatus(getString(R.string.setup_added))
                        }
                    }
                }
            }
        }
    }

    private fun needsLocalNetwork() = Build.VERSION.SDK_INT >= 37 &&
        ContextCompat.checkSelfPermission(this, LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED

    /** Android 17: sin "Dispositivos cercanos" no hay red de casa. Se pide y se reintenta. */
    private fun askLocalNetwork(then: () -> Unit) {
        afterNetwork = then
        askNetwork.launch(LOCAL_NETWORK)
    }

    private fun hideKeyboard() {
        WindowCompat.getInsetsController(window, input).hide(WindowInsetsCompat.Type.ime())
        input.clearFocus()
    }

    /** Atrás: lo mismo que Esc en la interfaz (cierra menús y paneles, sale del lector, vuelve a
     *  la vista anterior); en el inicio, la app pasa a segundo plano. */
    private fun back() {
        if (setup.visibility == View.VISIBLE) {
            // Viniendo de Ajustes con un server que andaba: atrás vuelve a él.
            if (server != null && !failed) hideSetup() else moveTaskToBack(true)
            return
        }
        web.evaluateJavascript("typeof window.__libraryBack === 'function' ? window.__libraryBack() : null") { r ->
            when (r) {
                "true" -> {}
                "false" -> moveTaskToBack(true)
                // Una interfaz sin el gancho (un server viejo): el historial de la WebView.
                else -> if (web.canGoBack()) web.goBack() else moveTaskToBack(true)
            }
        }
    }

    private fun openOutside(url: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_app, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        netCallback?.let { cb -> getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        main.removeCallbacksAndMessages(null)
        fileCallback?.onReceiveValue(null)
        web.destroy()
        super.onDestroy()
    }
}
