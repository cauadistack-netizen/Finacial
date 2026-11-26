package com.aurora.cam.video

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Estabilizador por giroscópio (como iPhone/Samsung): compensa os 3 giros da mão (inclusive
 * a rolagem), corrige o efeito "gelatina" do sensor (rolling shutter) e pode travar o horizonte.
 *
 * Os eixos/sinais do giroscópio em relação à imagem variam por aparelho e câmera, então são
 * AUTO-CALIBRADOS: o movimento medido na imagem (inteira e em cada metade) é comparado por
 * mínimos quadrados com o giro integrado no mesmo intervalo. Unidades: pixels da miniatura.
 */
class GyroStab(ctx: Context, private val key: String, cameraRealtime: Boolean) : SensorEventListener {
    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val prefs = ctx.getSharedPreferences("gyrocal", Context.MODE_PRIVATE)
    private val thread = HandlerThread("gyro").apply { start() }
    /** Soma a aplicar ao timestamp da câmera para cair na base dos sensores (boot time). */
    private val tsOffset = if (cameraRealtime) 0L else SystemClock.elapsedRealtimeNanos() - System.nanoTime()

    // ---- giro integrado (ângulo acumulado em cada eixo do aparelho)
    private val N = 4096
    private val gt = LongArray(N)
    private val gx = FloatArray(N); private val gy = FloatArray(N); private val gz = FloatArray(N)
    private var head = 0; private var count = 0
    private var ax = 0f; private var ay = 0f; private var az = 0f
    @Volatile private var gravRoll = 0f
    @Volatile private var gravOk = false

    // ---- calibração: d = A·(Δθx, Δθy); RS: Δd_u = β·m_u; rolagem: (Δd_v − β·m_v) = sr·Δθz·Δx
    private val sxx = DoubleArray(4)      // Σ θθᵀ (2x2)
    private val sxu = DoubleArray(2); private val sxv = DoubleArray(2)
    private var suu = 0.0; private var svv = 0.0; private var nCal = 0
    private var sMM = 0.0; private var sMD = 0.0
    private var sZZ = 0.0; private var sZD = 0.0
    var A = FloatArray(4); private set
    var beta = 0f; private set
    var sr = 0f; private set
    @Volatile var calibrated = false; private set
    var quality = 0f; private set

    init {
        prefs.getString(key, null)?.split(",")?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 6 }?.let {
            A = floatArrayOf(it[0], it[1], it[2], it[3]); beta = it[4]; sr = it[5]; calibrated = true; quality = 0.7f
        }
    }

    fun start(): GyroStab {
        val h = Handler(thread.looper)
        sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST, h) }
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME, h) }
        return this
    }

    fun stop() {
        sm.unregisterListener(this)
        thread.quitSafely()
        if (calibrated && nCal > 60) prefs.edit().putString(key, "${A[0]},${A[1]},${A[2]},${A[3]},$beta,$sr").apply()
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        if (e.sensor.type == Sensor.TYPE_ACCELEROMETER) pushGravity(e.values[0], e.values[1])
        else pushGyro(e.timestamp, e.values[0], e.values[1], e.values[2])
    }

    internal fun pushGravity(x: Float, y: Float) {
        if (x * x + y * y > 4f) { gravRoll = atan2(x, y); gravOk = true } else gravOk = false
    }

    internal fun pushGyro(ts: Long, wx: Float, wy: Float, wz: Float) = synchronized(this) {
        if (count > 0) {
            val dt = ((ts - gt[head]) * 1e-9f).coerceIn(0f, 0.05f)
            ax += wx * dt; ay += wy * dt; az += wz * dt
        }
        head = (head + 1) % N
        gt[head] = ts; gx[head] = ax; gy[head] = ay; gz[head] = az
        count = min(count + 1, N)
    }

    /** Ângulo acumulado (x, y, z) no instante t (base dos sensores). */
    private fun angleAt(t: Long): FloatArray? = synchronized(this) {
        if (count < 2) return null
        var i = head
        for (k in 0 until count - 1) {
            val j = (i - 1 + N) % N
            if (gt[j] <= t) {
                val f = if (gt[i] > gt[j]) ((t - gt[j]).toFloat() / (gt[i] - gt[j])).coerceIn(0f, 1f) else 1f
                return floatArrayOf(gx[j] + (gx[i] - gx[j]) * f, gy[j] + (gy[i] - gy[j]) * f, gz[j] + (gz[i] - gz[j]) * f)
            }
            i = j
        }
        floatArrayOf(gx[i], gy[i], gz[i])
    }

    /** Correção a aplicar no recorte (em pixels da miniatura / radianos da imagem). */
    class Warp(val sx: Float, val sy: Float, val rot: Float, val rsx: Float, val rsy: Float)

    private var lastAng: FloatArray? = null
    private var smooth: FloatArray? = null
    private var rollEst = 0f

    /**
     * Um quadro novo. [tsCam]: timestamp da câmera; [skewNs]: tempo de leitura do sensor;
     * [d], [dL], [dR]: movimento medido na imagem inteira e nas metades esquerda/direita (ou null);
     * [halfDx]: distância entre os centros das metades; [maxShift]: margem disponível (px);
     * [horizon]: travar horizonte.
     */
    fun frame(tsCam: Long, skewNs: Long, d: FloatArray?, dL: FloatArray?, dR: FloatArray?, halfDx: Float,
              maxShift: Float, maxRot: Float, horizon: Boolean): Warp? {
        val t = tsCam + tsOffset + skewNs / 2
        val ang = angleAt(t) ?: return null
        val prev = lastAng
        lastAng = ang
        if (prev == null) { smooth = ang.copyOf(); return null }
        val dtx = ang[0] - prev[0]; val dty = ang[1] - prev[1]; val dtz = ang[2] - prev[2]
        // ---- calibração online (só com movimento suficiente e medição confiável)
        if (d != null && dL != null && dR != null && (abs(dtx) + abs(dty) > 0.0015f) && abs(d[0]) < 12f && abs(d[1]) < 12f) {
            sxx[0] += dtx * dtx.toDouble(); sxx[1] += dtx * dty.toDouble(); sxx[3] += dty * dty.toDouble()
            sxu[0] += dtx * d[0].toDouble(); sxu[1] += dty * d[0].toDouble()
            sxv[0] += dtx * d[1].toDouble(); sxv[1] += dty * d[1].toDouble()
            suu += d[0] * d[0].toDouble(); svv += d[1] * d[1].toDouble()
            val ddu = dR[0] - dL[0]; val ddv = dR[1] - dL[1]
            sMM += d[0] * d[0].toDouble(); sMD += d[0] * ddu.toDouble()
            nCal++
            if (nCal >= 40) solve()
            if (abs(dtz) > 0.002f) { val z = dtz * halfDx; val r = ddv - beta * d[1]; sZZ += z * z.toDouble(); sZD += z * r.toDouble(); if (sZZ > 0) sr = (sZD / sZZ).toFloat() }
        }
        if (!calibrated) return null
        // ---- caminho suave (câmera virtual) com seguimento adaptativo perto da margem
        val s = smooth ?: ang.copyOf().also { smooth = it }
        val gain = sqrt(A[0] * A[0] + A[1] * A[1] + A[2] * A[2] + A[3] * A[3]) / 1.4142f
        val maxAng = maxShift / max(gain, 1f)
        for (k in 0..1) {
            val e = ang[k] - s[k]
            val over = (abs(e) / maxAng).coerceIn(0f, 1.5f)
            val a = 0.025f + 0.35f * over * over * over
            s[k] += a * e
            if (abs(ang[k] - s[k]) > maxAng) s[k] = ang[k] - maxAng * Math.signum(ang[k] - s[k])
        }
        // rolagem: suave, ou travada no horizonte (gravidade + giro, filtro complementar)
        val cz: Float
        if (horizon && gravOk) {
            rollEst = 0.97f * (rollEst + dtz) + 0.03f * gravRoll
            cz = rollEst.coerceIn(-maxRot, maxRot)
        } else {
            val e = ang[2] - s[2]
            s[2] += (0.03f + 0.3f * (abs(e) / (maxRot * 0.8f)).coerceIn(0f, 1.5f).let { it * it }) * e
            cz = (ang[2] - s[2]).coerceIn(-maxRot, maxRot)
            rollEst = gravRoll
        }
        val cx = ang[0] - s[0]; val cy = ang[1] - s[1]
        val shx = A[0] * cx + A[1] * cy; val shy = A[2] * cx + A[3] * cy
        // gelatina: velocidade da imagem neste quadro × β (por unidade de largura)
        val mx = A[0] * dtx + A[1] * dty; val my = A[2] * dtx + A[3] * dty
        // o giro da imagem tem a mesma magnitude do giro do aparelho: da calibração só vem o sinal
        val rot = if (abs(sr) > 0.3f) Math.signum(sr) * cz else 0f
        return Warp(shx, shy, rot, beta * 2f * mx, beta * 2f * my)
    }

    private fun solve() {
        val a = sxx[0]; val b = sxx[1]; val c = sxx[3]
        val det = a * c - b * b
        if (det <= 1e-12) return
        val a0 = (c * sxu[0] - b * sxu[1]) / det; val a1 = (a * sxu[1] - b * sxu[0]) / det
        val a2 = (c * sxv[0] - b * sxv[1]) / det; val a3 = (a * sxv[1] - b * sxv[0]) / det
        // R² do ajuste (quanto do movimento da imagem o giroscópio explica)
        val resU = suu - (a0 * sxu[0] + a1 * sxu[1]); val resV = svv - (a2 * sxv[0] + a3 * sxv[1])
        val r2 = 1.0 - (resU + resV) / max(suu + svv, 1e-9)
        A = floatArrayOf(a0.toFloat(), a1.toFloat(), a2.toFloat(), a3.toFloat())
        if (sMM > 0) beta = (sMD / sMM).toFloat().coerceIn(-0.6f, 0.6f)
        quality = r2.toFloat()
        // aceita só se a matriz parece um giro de verdade (ganho dominante e ajuste bom)
        val g = sqrt(a0 * a0 + a1 * a1 + a2 * a2 + a3 * a3)
        calibrated = r2 > 0.55 && g > 50
    }
}
