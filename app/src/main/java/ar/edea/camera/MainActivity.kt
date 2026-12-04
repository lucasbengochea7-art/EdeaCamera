package ar.edea.camera

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MainActivity : ComponentActivity() {

    private lateinit var preview: PreviewView
    private lateinit var folderChip: TextView
    private lateinit var countChip: TextView
    private lateinit var gpsDot: View
    private lateinit var gpsText: TextView
    private lateinit var gpsSub: TextView
    private lateinit var shutter: FrameLayout
    private lateinit var flash: View
    private lateinit var lm: LocationManager
    private var imageCapture: ImageCapture? = null
    private var best: Location? = null
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("edea", MODE_PRIVATE) }
    private val root by lazy { File(getExternalFilesDir(null), "EdeaCamera").apply { mkdirs() } }

    private val folderName get() = prefs.getString("folder", "General") ?: "General"
    private fun currentDir() = File(root, folderName).apply { mkdirs() }
    private fun photos() = currentDir().listFiles { f -> f.name.endsWith(".jpg") }
        ?.sortedBy { it.name } ?: emptyList()
    private fun folders() = root.listFiles { f -> f.isDirectory }
        ?.map { it.name }?.sorted() ?: emptyList()

    private val locListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            val b = best
            if (b == null || loc.provider == LocationManager.GPS_PROVIDER ||
                System.currentTimeMillis() - b.time > 30000) best = loc
            updateStatus()
        }
        @Deprecated("old API") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
        override fun onProviderEnabled(p: String) {}
        override fun onProviderDisabled(p: String) {}
    }

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { res ->
        if (res[Manifest.permission.CAMERA] == true && res[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            startCamera(); startLocation()
            if (!prefs.contains("folder")) showFolderDialog()
        } else toast("Hacen falta los permisos de cámara y ubicación")
    }

    private val ticker = object : Runnable {
        override fun run() { updateStatus(); handler.postDelayed(this, 2000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        buildUi()
        updateStatus()
        permLauncher.launch(arrayOf(Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        handler.post(ticker)
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(ticker)
        try { lm.removeUpdates(locListener) } catch (_: Exception) {}
    }

    // ---------- UI ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun shape(color: Int, radiusDp: Int = 0, oval: Boolean = false) = GradientDrawable().apply {
        setColor(color)
        if (oval) shape = GradientDrawable.OVAL else cornerRadius = dp(radiusDp).toFloat()
    }
    private fun chip(t: String) = TextView(this).apply {
        text = t; setTextColor(Color.WHITE); textSize = 14f; typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(14), dp(8), dp(14), dp(8)); background = shape(0x55FFFFFF, 20)
    }

    private fun circleButton(icon: String, label: String, onClick: () -> Unit): LinearLayout {
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        val b = TextView(this).apply {
            text = icon; textSize = 22f; gravity = Gravity.CENTER
            background = shape(0x55FFFFFF, oval = true); setOnClickListener { onClick() }
        }
        c.addView(b, LinearLayout.LayoutParams(dp(56), dp(56)))
        c.addView(TextView(this).apply {
            text = label; setTextColor(Color.WHITE); textSize = 12f; gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        })
        return c
    }

    private fun buildUi() {
        val rootView = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        preview = PreviewView(this)
        rootView.addView(preview, ViewGroup.LayoutParams(-1, -1))

        // Panel superior
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(40), dp(16), dp(24))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xCC000000.toInt(), 0x00000000))
        }
        val row1 = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        folderChip = chip("").apply { setOnClickListener { showFolderDialog() }; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END }
        countChip = chip("")
        row1.addView(folderChip, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })
        row1.addView(countChip)
        top.addView(row1)

        val row2 = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(14), 0, 0) }
        gpsDot = View(this).apply { background = shape(Color.GRAY, oval = true) }
        row2.addView(gpsDot, LinearLayout.LayoutParams(dp(12), dp(12)).apply { rightMargin = dp(10) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        gpsText = TextView(this).apply { setTextColor(Color.WHITE); textSize = 15f; typeface = Typeface.MONOSPACE }
        gpsSub = TextView(this).apply { setTextColor(0xFFDDDDDD.toInt()); textSize = 12f }
        col.addView(gpsText); col.addView(gpsSub)
        row2.addView(col)
        top.addView(row2)
        rootView.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // Panel inferior
        val bottom = LinearLayout(this).apply {
            gravity = Gravity.CENTER; setPadding(dp(24), dp(40), dp(24), dp(32))
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xCC000000.toInt(), 0x00000000))
        }
        shutter = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Color.TRANSPARENT); setStroke(dp(4), Color.WHITE)
            }
            setOnClickListener { takePhoto() }
        }
        shutter.addView(View(this).apply { background = shape(Color.WHITE, oval = true) },
            FrameLayout.LayoutParams(dp(62), dp(62), Gravity.CENTER))
        val side = { LinearLayout.LayoutParams(0, -2, 1f) }
        bottom.addView(circleButton("📦", "ZIP") { shareZip() }, side())
        bottom.addView(shutter, LinearLayout.LayoutParams(dp(82), dp(82)))
        bottom.addView(circleButton("📤", "Enviar") { shareFiles() }, side())
        rootView.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        flash = View(this).apply { setBackgroundColor(Color.WHITE); alpha = 0f; isClickable = false }
        rootView.addView(flash, ViewGroup.LayoutParams(-1, -1))
        setContentView(rootView)
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    private fun updateStatus() {
        folderChip.text = "📁  $folderName  ▾"
        val n = photos().size
        countChip.text = "$n ${if (n == 1) "foto" else "fotos"}"
        val b = best
        val fresh = b != null && System.currentTimeMillis() - b.time <= 60000
        if (b == null || !fresh) {
            gpsDot.background = shape(if (b == null) Color.GRAY else 0xFFF44336.toInt(), oval = true)
            gpsText.text = if (b == null) "Buscando GPS…" else "Señal GPS antigua"
            gpsSub.text = "Salí a cielo abierto y esperá unos segundos"
            shutter.alpha = 0.4f
        } else {
            val col = when { b.accuracy <= 10 -> 0xFF4CAF50.toInt(); b.accuracy <= 30 -> 0xFFFFC107.toInt()
                else -> 0xFFF44336.toInt() }
            gpsDot.background = shape(col, oval = true)
            gpsText.text = "%.6f, %.6f".format(Locale.US, b.latitude, b.longitude)
            gpsSub.text = "Precisión ±%.0f m · %s".format(Locale.US, b.accuracy,
                if (b.provider == LocationManager.GPS_PROVIDER) "GPS" else "Red")
            shutter.alpha = 1f
        }
    }

    // ---------- Relevamientos (carpetas) ----------
    private fun clean(s: String) = s.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(40)

    private fun setFolder(n: String) {
        prefs.edit().putString("folder", n).apply()
        currentDir(); updateStatus()
    }

    private fun showFolderDialog() {
        val names = folders()
        val items = (names + "＋  Nuevo relevamiento…").toTypedArray()
        AlertDialog.Builder(this).setTitle("Elegí el relevamiento")
            .setItems(items) { _, i -> if (i == names.size) showNewDialog() else setFolder(names[i]) }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun showNewDialog() {
        val et = EditText(this).apply {
            hint = "Ej: Loteo Norte 2026"; inputType = InputType.TYPE_CLASS_TEXT; setSingleLine()
        }
        val box = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(et) }
        AlertDialog.Builder(this).setTitle("Nuevo relevamiento").setView(box)
            .setPositiveButton("Crear") { _, _ ->
                val n = clean(et.text.toString())
                if (n.isEmpty()) toast("Escribí un nombre") else setFolder(n)
            }.setNegativeButton("Cancelar", null).show()
    }

    // ---------- Cámara y GPS ----------
    private fun startCamera() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            val p = f.get()
            val pv = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build()
            p.unbindAll()
            p.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, pv, imageCapture)
        }, ContextCompat.getMainExecutor(this))
    }

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED) return
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER))
            if (lm.isProviderEnabled(p)) lm.requestLocationUpdates(p, 1000L, 0f, locListener)
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) toast("Activá la ubicación del teléfono")
    }

    private fun takePhoto() {
        val ic = imageCapture ?: return
        val loc = best
        if (loc == null || System.currentTimeMillis() - loc.time > 60000) {
            toast("Todavía no hay posición GPS reciente. Esperá unos segundos."); return
        }
        val dir = currentDir()
        val name = folderName.replace(' ', '_') + "_" +
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
        val file = File(dir, name)
        flash.animate().cancel(); flash.alpha = 0.8f; flash.animate().alpha(0f).setDuration(180).start()
        ic.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(),
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(r: ImageCapture.OutputFileResults) {
                    try {
                        val e = ExifInterface(file)
                        e.setGpsInfo(loc)
                        e.setAttribute(ExifInterface.TAG_USER_COMMENT,
                            "EdeaCamera GPS +-%.0f m (%s)".format(Locale.US, loc.accuracy, loc.provider))
                        e.saveAttributes()
                        copyToGallery(file)
                    } catch (ex: Exception) { toast("Error EXIF: ${ex.message}") }
                    updateStatus()
                }
                override fun onError(ex: ImageCaptureException) { toast("Error: ${ex.message}") }
            })
    }

    private fun copyToGallery(file: File) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/EdeaCamera/$folderName")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return
        contentResolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } }
    }

    // ---------- Envío ----------
    private fun shareFiles() {
        val files = photos()
        if (files.isEmpty()) { toast("No hay fotos en este relevamiento"); return }
        send(files, "application/octet-stream")
    }

    private fun shareZip() {
        val files = photos()
        if (files.isEmpty()) { toast("No hay fotos en este relevamiento"); return }
        val zip = File(cacheDir, folderName.replace(' ', '_') + "_" +
            SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) + ".zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            files.forEach { f ->
                z.putNextEntry(ZipEntry(f.name)); f.inputStream().use { it.copyTo(z) }; z.closeEntry()
            }
        }
        send(listOf(zip), "application/zip")
    }

    private fun send(files: List<File>, mime: String) {
        val uris = ArrayList(files.map { FileProvider.getUriForFile(this, "$packageName.fileprovider", it) })
        val i = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type = mime
            if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0])
            else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("", uris[0]).also { c ->
                uris.drop(1).forEach { c.addItem(ClipData.Item(it)) } }
        }
        startActivity(Intent.createChooser(i, "Enviar"))
    }
}
