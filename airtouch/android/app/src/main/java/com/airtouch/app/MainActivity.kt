package com.airtouch.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.text.InputType
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val bg = 0xFF05070D.toInt()
    private val card = 0xFF0B1220.toInt()
    private val cyan = 0xFF00E5FF.toInt()
    private val magenta = 0xFFFF2BD6.toInt()
    private val ok = 0xFF9DFF5B.toInt()
    private val dim = 0xFF8FA3B8.toInt()

    private val ui = Handler(Looper.getMainLooper())
    private val dp by lazy { resources.displayMetrics.density }

    private lateinit var camStatus: TextView
    private lateinit var camBtn: Button
    private lateinit var a11yStatus: TextView
    private lateinit var a11yBtn: Button
    private lateinit var modelStatus: TextView
    private lateinit var modelBtn: Button
    private lateinit var startBtn: Button
    private lateinit var targets: RadioGroup
    private lateinit var a11yCard: LinearLayout
    private lateinit var pcCard: LinearLayout
    private lateinit var pcHost: EditText
    private lateinit var pcCode: EditText
    private lateinit var pcFind: Button
    private lateinit var pauseBtn: Button
    private lateinit var crashCard: LinearLayout
    private lateinit var batteryStatus: TextView
    private lateinit var batteryBtn: Button

    private var downloading = false

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        // versões antigas baixavam o modelo do rosto (olhos); não é mais usado
        runCatching { java.io.File(filesDir, "face_landmarker.task").delete() }
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        ui.post(tick)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(tick)
    }

    // ------------------------------------------------------------------

    private fun hasCamera() =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /** Ligado nos ajustes do Android (pode estar "ligado" mas travado). */
    private fun a11yEnabledInSettings(): Boolean {
        val s = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        return s?.contains("$packageName/") == true
    }

    /** Ligado E rodando de verdade. */
    private fun a11yOn() = AirAccessibilityService.instance != null

    private fun refresh() {
        val cam = hasCamera()
        val a11y = a11yOn()
        val models = ModelStore.ready(this)
        val running = TrackingService.running
        val pc = Prefs.target(this) == Target.PC

        setStatus(camStatus, cam, "Câmera liberada", "Falta liberar a câmera")
        camBtn.visibility = if (cam) View.GONE else View.VISIBLE

        a11yCard.visibility = if (pc) View.GONE else View.VISIBLE
        pcCard.visibility = if (pc) View.VISIBLE else View.GONE
        if (!a11y && a11yEnabledInSettings()) {
            // O Android deixa marcado, mas o serviço parou (normalmente depois do app fechar sozinho).
            a11yStatus.text = "⚠  O controle travou. Nos ajustes, DESLIGUE e LIGUE de novo o AirTouch"
            a11yStatus.setTextColor(magenta)
        } else {
            setStatus(a11yStatus, a11y, "Controle do celular ligado", "Falta ligar o controle do celular")
        }
        a11yBtn.visibility = if (a11y) View.GONE else View.VISIBLE
        crashCard.visibility = if (AirApp.crashFile(this).exists()) View.VISIBLE else View.GONE
        val pm = getSystemService(android.os.PowerManager::class.java)
        val freeBattery = pm.isIgnoringBatteryOptimizations(packageName)
        setStatus(batteryStatus, freeBattery, "Bateria sem restrições", "O Android pode fechar o AirTouch para economizar bateria")
        batteryBtn.visibility = if (freeBattery) View.GONE else View.VISIBLE

        if (!downloading) {
            setStatus(modelStatus, models, "Inteligência baixada", "Falta baixar a inteligência (uns 8 MB)")
            modelBtn.visibility = if (models) View.GONE else View.VISIBLE
        }

        val pcOk = Prefs.pcHost(this).isNotEmpty()
        val allOk = cam && models && (if (pc) pcOk else a11y)
        startBtn.isEnabled = allOk || running
        startBtn.alpha = if (allOk || running) 1f else 0.4f
        startBtn.text = if (running) "DESLIGAR" else "LIGAR"
        styleButton(startBtn, if (running) magenta else cyan, filled = true)
        pauseBtn.visibility = if (running) View.VISIBLE else View.GONE
        pauseBtn.text = if (TrackingService.paused) "Continuar" else "Pausar"
        for (i in 0 until targets.childCount) targets.getChildAt(i).isEnabled = !running
        pcHost.isEnabled = !running
        pcCode.isEnabled = !running
        pcFind.isEnabled = !running
    }

    private fun setStatus(tv: TextView, good: Boolean, yes: String, no: String) {
        tv.text = (if (good) "✓  " else "○  ") + (if (good) yes else no)
        tv.setTextColor(if (good) ok else Color.WHITE)
    }

    // ------------------------------------------------------------------
    // Interface
    // ------------------------------------------------------------------

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(p(20), p(36), p(20), p(32))
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            addView(root)
        }
        setContentView(scroll)

        root.addView(text("AIRTOUCH", 30f, cyan, bold = true))
        root.addView(text("Controle o celular ou o PC com o dedo", 14f, dim).also { margin(it, 0, 2, 0, 18) })

        // aviso de erro da última vez
        crashCard = card("O app fechou sozinho da última vez")
        crashCard.addView(text("Se acontecer de novo, toque em \"Copiar erro\" e me mande o texto.", 12f, dim))
        crashCard.addView(button("Copiar erro") {
            val txt = runCatching { AirApp.crashFile(this).readText() }.getOrDefault("")
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            cm.setPrimaryClip(android.content.ClipData.newPlainText("AirTouch erro", txt))
            Toast.makeText(this, "Erro copiado", Toast.LENGTH_SHORT).show()
        })
        crashCard.addView(button("Apagar aviso") { AirApp.crashFile(this).delete(); refresh() })
        root.addView(crashCard)

        // 0. o que controlar
        val c0 = card("O que você quer controlar?")
        targets = RadioGroup(this).apply { orientation = LinearLayout.VERTICAL }
        listOf("Este celular", "Um computador (PC) na mesma rede Wi-Fi").forEachIndexed { i, n ->
            targets.addView(RadioButton(this).apply {
                id = 200 + i
                text = n
                setTextColor(Color.WHITE)
                textSize = 15f
                isChecked = Prefs.target(this@MainActivity).ordinal == i
            })
        }
        targets.setOnCheckedChangeListener { _, id ->
            Prefs.setTarget(this, Target.values()[id - 200]); refresh()
        }
        c0.addView(targets)
        root.addView(c0)

        // 1. câmera
        val c1 = card("1 · Câmera")
        camStatus = text("", 15f, Color.WHITE)
        camBtn = button("Liberar câmera") { askPermissions() }
        c1.addView(camStatus); c1.addView(camBtn)
        root.addView(c1)

        // 2. controle do celular
        val c2 = card("2 · Controle do celular")
        a11yCard = c2
        a11yStatus = text("", 15f, Color.WHITE)
        val hint = text(
            "Vai abrir os ajustes. Procure o AirTouch e ligue. " +
                "Se o Android avisar que a opção está bloqueada, vá em Informações do app AirTouch, " +
                "toque nos 3 pontinhos e escolha \"Permitir configurações restritas\".",
            12f, dim
        )
        a11yBtn = button("Abrir ajustes") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        c2.addView(a11yStatus); c2.addView(hint); c2.addView(a11yBtn)
        root.addView(c2)

        // 2b. computador
        pcCard = card("2 · Computador")
        pcCard.addView(text(
            "No computador, abra o programa AirTouch PC e escolha \"Usar o celular como câmera\". " +
                "Ele mostra o endereço e o código. Celular e PC precisam estar no mesmo Wi-Fi.",
            12f, dim
        ))
        pcHost = edit("Endereço do PC (ex: 192.168.0.10)", Prefs.pcHost(this), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI) {
            Prefs.setPcHost(this, it); refresh()
        }
        pcCode = edit("Código (4 números)", Prefs.pcCode(this), InputType.TYPE_CLASS_NUMBER) {
            Prefs.setPcCode(this, it)
        }
        pcFind = button("Procurar PC na rede") { findPc() }
        pcCard.addView(pcHost); pcCard.addView(pcCode); pcCard.addView(pcFind)
        root.addView(pcCard)

        // não deixar o sistema fechar o app (Xiaomi/Poco/Redmi fecham muito)
        val xiaomi = Build.MANUFACTURER.lowercase().let { it.contains("xiaomi") || it.contains("poco") || it.contains("redmi") } ||
            Build.BRAND.lowercase().let { it.contains("poco") || it.contains("redmi") || it.contains("xiaomi") }
        val cb = card(if (xiaomi) "Importante no Poco / Xiaomi" else "Não deixar o Android fechar o AirTouch")
        batteryStatus = text("", 15f, Color.WHITE)
        batteryBtn = button("Liberar bateria") {
            runCatching {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName")))
            }.onFailure { openAppSettings() }
        }
        cb.addView(batteryStatus); cb.addView(batteryBtn)
        if (xiaomi) {
            cb.addView(text(
                "O sistema da Xiaomi fecha apps em segundo plano. Por isso o AirTouch pode funcionar uma vez e depois parar. Faça os 3 passos:\n" +
                    "1. Toque em \"Início automático\" e ligue o AirTouch.\n" +
                    "2. Toque em \"Ajustes do app\" > Economia de bateria > Sem restrições.\n" +
                    "3. Abra os apps recentes, segure o AirTouch e toque no cadeado 🔒.",
                12f, dim
            ))
            cb.addView(button("Início automático") {
                val i = Intent().setComponent(android.content.ComponentName(
                    "com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))
                runCatching { startActivity(i) }.onFailure { openAppSettings() }
            })
            cb.addView(button("Ajustes do app") { openAppSettings() })
        }
        root.addView(cb)

        // 3. inteligência
        val c3 = card("3 · Inteligência artificial")
        modelStatus = text("", 15f, Color.WHITE)
        modelBtn = button("Baixar agora") { downloadModels() }
        c3.addView(modelStatus); c3.addView(modelBtn)
        root.addView(c3)

        // modo
        val c4 = card("Ajustes")
        c4.addView(Switch(this).apply {
            text = "Estabilizar tremor (tremor essencial): mede o seu tremor e segura o cursor e os toques"
            setTextColor(Color.WHITE)
            isChecked = Prefs.tremor(this@MainActivity)
            setOnCheckedChangeListener { _: CompoundButton, v: Boolean ->
                Prefs.setTremor(this@MainActivity, v); TrackingService.settingsChanged(this@MainActivity)
            }
        })
        c4.addView(Switch(this).apply {
            text = "Modo CONTROLE REMOTO (só gestos grandes, para vídeos e redes sociais). Desligado = modo cursor, com todas as opções"
            setTextColor(Color.WHITE)
            isChecked = Prefs.remoteMode(this@MainActivity)
            setOnCheckedChangeListener { _: CompoundButton, v: Boolean ->
                Prefs.setRemoteMode(this@MainActivity, v); TrackingService.settingsChanged(this@MainActivity)
            }
        }.also { margin(it, 0, 8, 0, 0) })
        val gpu = Switch(this).apply {
            text = "Modo rápido (usa a placa de vídeo; desligue se o app fechar sozinho)"
            setTextColor(Color.WHITE)
            isChecked = Prefs.gpu(this@MainActivity)
            setOnCheckedChangeListener { _: CompoundButton, v: Boolean -> Prefs.setGpu(this@MainActivity, v) }
        }
        margin(gpu, 0, 8, 0, 0)
        c4.addView(gpu)
        c4.addView(slider("Alcance (maior = mexe menos a mão)", Prefs.reach(this), 0.6f, 2.0f) {
            Prefs.setReach(this, it)
        })
        c4.addView(slider("Altura da mão (para a direita = mão mais baixa, bom para trabalhar sentado)", Prefs.height(this), 0f, 1f) {
            Prefs.setHeight(this, it)
        })
        c4.addView(text("Como tocar", 13f, dim).also { margin(it, 0, 12, 0, 0) })
        val modes = listOf(
            "push" to "✋ APROXIMAR a mão da câmera (afastar solta)",
            "pinch" to "🤏 PINÇA (polegar na ponta do indicador)",
            "bend" to "☝️ DOBRAR o dedo indicador"
        )
        c4.addView(RadioGroup(this).apply {
            val cur = Prefs.touchMode(this@MainActivity)
            modes.forEachIndexed { i, (id, label) ->
                addView(RadioButton(this@MainActivity).apply {
                    this.id = 7000 + i
                    text = label
                    setTextColor(Color.WHITE)
                    isChecked = id == cur
                })
            }
            setOnCheckedChangeListener { _, checked ->
                val m = modes.getOrNull(checked - 7000)?.first ?: return@setOnCheckedChangeListener
                Prefs.setTouchMode(this@MainActivity, m); TrackingService.settingsChanged(this@MainActivity)
            }
        })
        root.addView(c4)

        // ligar
        startBtn = button("LIGAR") { toggle() }
        margin(startBtn, 0, 8, 0, 0)
        root.addView(startBtn)
        pauseBtn = button("Pausar") { TrackingService.togglePause(this); ui.postDelayed({ refresh() }, 300) }
        root.addView(pauseBtn)

        // como usar
        val help = card("Como usar")
        help.addView(
            text(
                "ESTABILIZADOR DE TREMOR ligado: o app mede o seu tremor sozinho e segura o cursor parado\n" +
                    "enquanto a mão só treme. Movimentos de verdade passam normalmente.\n\n" +
                "É como uma tela de toque no ar:\n\n" +
                    "☝️ APONTE COM O INDICADOR = o cursor fica na ponta do dedo\n\n" +
                    "✋ TOCAR = aproximar a mão da câmera rapidinho (uns 3 a 5 cm); afastar = soltar\n" +
                    "     • aproximar e afastar = toque\n" +
                    "     • aproximar e manter PARADO = toque longo (o dedo virtual não treme)\n" +
                    "     • aproximar e mover a mão = arrastar / rolar (a tela anda quase o dobro)\n" +
                    "     Chegar perto devagar não toca. O anel enche conforme a mão se aproxima.\n" +
                    "     (Prefere a pinça ou dobrar o dedo? Escolha em \"Como tocar\" nos ajustes.)\n\n" +
                    "⚡ DEDO RÁPIDO para cima = próximo (feed, reels) · para baixo = anterior\n\n" +
                    "🤟🤟 UM \"L\" EM CADA MÃO (indicador para cima, polegar para o lado), meio segundo = MENU EM RODA\n" +
                    "     APPS ▸ (câmera, YouTube, Instagram, WhatsApp, TikTok, Spotify, navegador, galeria, ajustes)\n" +
                    "     MÍDIA ▸ (tocar/pausar, próxima, anterior, volume, mudo)\n" +
                    "     SISTEMA ▸ (lanterna, Wi-Fi, notificações, central, recentes, bloquear)\n" +
                    "     + curtir ❤, print e tocar/pausar direto.\n" +
                    "     Leve o cursor até o item e toque. O meio da roda volta. L + L de novo fecha.\n\n" +
                    "🙌 DUAS MÃOS: toque com as duas e afaste uma da outra = zoom (junte = diminuir)\n\n" +
                    "NAVEGAÇÃO IGUAL AO SEU CELULAR (toque na borda e deslize):\n" +
                    "     • de baixo para cima = início (segurar = apps recentes)\n" +
                    "     • embaixo, para o lado = trocar de app\n" +
                    "     • da esquerda ou direita para dentro = voltar\n" +
                    "     • de cima para baixo = notificações (esquerda) / central de controle (direita)\n\n" +
                    "MODO CONTROLE REMOTO (opção), de até uns 2 metros, sem mirar nada:\n" +
                    "     ✋ mão rápido para CIMA = próximo vídeo / rolar\n" +
                    "     ✋ mão rápido para BAIXO = anterior\n" +
                    "     ✋ mão rápido para a ESQUERDA = voltar\n" +
                    "     ✋ mão rápido para a DIREITA = avançar 10 s\n" +
                    "     🤏 pinça rápida (polegar na ponta do indicador) = pausar / continuar\n" +
                    "     🤏🤏 pinça dupla = curtir ❤\n" +
                    "     🤏 pinça segurando e subir/descer a mão = volume\n\n" +
                    "Pausar: pela notificação ou pelo botão aqui. " +
                    "Dica: deixe o aparelho parado na sua frente, com o rosto bem iluminado.",
                13f, Color.WHITE
            )
        )
        root.addView(help)
    }

    // ------------------------------------------------------------------
    // Ações
    // ------------------------------------------------------------------

    private fun askPermissions() {
        val list = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) list.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissions(list.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        refresh()
    }

    private fun downloadModels() {
        downloading = true
        modelBtn.isEnabled = false
        ModelStore.download(
            this,
            onProgress = { pct -> runOnUiThread { modelStatus.text = "Baixando... $pct%" } },
            onDone = { okDone, err ->
                runOnUiThread {
                    downloading = false
                    modelBtn.isEnabled = true
                    if (!okDone) Toast.makeText(this, "Erro ao baixar: $err", Toast.LENGTH_LONG).show()
                    refresh()
                }
            }
        )
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
    }

    private fun findPc() {
        pcFind.isEnabled = false
        pcFind.text = "Procurando..."
        PcLink.discover(this, 4) { list ->
            runOnUiThread {
                pcFind.isEnabled = true
                pcFind.text = "Procurar PC na rede"
                if (list.isEmpty()) {
                    Toast.makeText(
                        this,
                        "Não achei. Confira se o AirTouch PC está aberto e no mesmo Wi-Fi, ou digite o endereço.",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    val f = list.first()
                    pcHost.setText(f.host)
                    Prefs.setPcHost(this, f.host)
                    Toast.makeText(this, "Achei: ${f.name} (${f.host})", Toast.LENGTH_LONG).show()
                    refresh()
                }
            }
        }
    }

    private fun toggle() {
        if (TrackingService.running) {
            TrackingService.stop(this)
            ui.postDelayed({ refresh() }, 500)
        } else {
            if (Prefs.target(this) == Target.PC && Prefs.pcCode(this).isEmpty()) {
                Toast.makeText(this, "Digite o código que aparece no AirTouch PC", Toast.LENGTH_LONG).show()
                return
            }
            TrackingService.start(this)
            val msg = if (Prefs.target(this) == Target.PC)
                "Ligado! Deixe o celular parado de frente para você."
            else "Ligado! Pode sair do app e usar o celular."
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            ui.postDelayed({ refresh() }, 800)
        }
    }

    // ------------------------------------------------------------------
    // Ajudas de desenho
    // ------------------------------------------------------------------

    private fun p(v: Int) = (v * dp).toInt()

    private fun margin(v: View, l: Int, t: Int, r: Int, b: Int) {
        val lp = (v.layoutParams as? LinearLayout.LayoutParams)
            ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.setMargins(p(l), p(t), p(r), p(b))
        v.layoutParams = lp
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(0, p(4), 0, p(4))
    }

    private fun card(title: String): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(p(16), p(14), p(16), p(14))
            background = GradientDrawable().apply {
                setColor(card)
                cornerRadius = 16 * dp
                setStroke(p(1), 0x5500E5FF)
            }
        }
        margin(c, 0, 0, 0, 12)
        c.addView(text(title, 16f, cyan, bold = true))
        return c
    }

    private fun styleButton(b: Button, color: Int, filled: Boolean) {
        b.background = GradientDrawable().apply {
            cornerRadius = 14 * dp
            if (filled) setColor(color) else setStroke(p(2), color)
        }
        b.setTextColor(if (filled) Color.BLACK else color)
    }

    private fun edit(hint: String, value: String, type: Int, onChange: (String) -> Unit) = EditText(this).apply {
        this.hint = hint
        setText(value)
        inputType = type
        setTextColor(Color.WHITE)
        setHintTextColor(dim)
        textSize = 15f
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = onChange(s?.toString() ?: "")
        })
    }

    private fun slider(title: String, value: Float, min: Float, max: Float, onChange: (Float) -> Unit): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(text(title, 13f, dim).also { margin(it, 0, 12, 0, 0) })
        box.addView(SeekBar(this).apply {
            this.max = 100
            progress = (((value - min) / (max - min)) * 100).toInt().coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) onChange(min + p / 100f * (max - min))
                }

                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {
                    TrackingService.settingsChanged(this@MainActivity)
                }
            })
        })
        return box
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        gravity = Gravity.CENTER
        styleButton(this, cyan, filled = false)
        setOnClickListener { onClick() }
        margin(this, 0, 8, 0, 0)
    }
}
