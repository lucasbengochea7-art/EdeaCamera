package ar.edea.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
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
    private lateinit var status: TextView
    private lateinit var lm: LocationManager
    private var imageCapture: ImageCapture? = null
    private var best: Location? = null
    private val photoDir by lazy { File(getExternalFilesDir(null), "EdeaCamera").apply { mkdirs() } }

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
        if (res[Manifest.permission.CAMERA] == true &&
            (res[Manifest.permission.ACCESS_FINE_LOCATION] == true)) {
            startCamera(); startLocation()
        } else toast("Hacen falta los permisos de cámara y ubicación")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        buildUi()
        permLauncher.launch(arrayOf(
            Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    override fun onDestroy() {
        super.onDestroy()
        try { lm.removeUpdates(locListener) } catch (_: Exception) {}
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        preview = PreviewView(this)
        root.addView(preview, ViewGroup.LayoutParams(-1, -1))

        status = TextView(this).apply {
            setTextColor(Color.WHITE); setBackgroundColor(0xAA000000.toInt())
            textSize = 13f; setPadding(dp(12), dp(36), dp(12), dp(8))
            text = "Buscando GPS..."
        }
        root.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xAA000000.toInt())
            setPadding(dp(8), dp(12), dp(8), dp(28))
        }
        fun btn(t: String, f: () -> Unit) = Button(this).apply {
            text = t; setOnClickListener { f() }
        }
        val lp = { LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(4), 0, dp(4), 0) } }
        bar.addView(btn("ZIP") { shareZip() }, lp())
        bar.addView(btn("FOTO") { takePhoto() }, lp())
        bar.addView(btn("ENVIAR") { shareFiles() }, lp())
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    private fun todayFiles(): List<File> {
        val p = "EDEA_" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        return photoDir.listFiles()?.filter { it.name.startsWith(p) && it.name.endsWith(".jpg") }
            ?.sortedBy { it.name } ?: emptyList()
    }

    private fun updateStatus() {
        val b = best
        val gps = if (b == null) "Buscando GPS..." else
            "%.6f, %.6f  (±%.0f m)".format(b.latitude, b.longitude, b.accuracy)
        status.text = "$gps\nFotos de hoy: ${todayFiles().size}"
    }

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
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            if (lm.isProviderEnabled(p)) lm.requestLocationUpdates(p, 1000L, 0f, locListener)
        }
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) toast("Activá la ubicación del teléfono")
        updateStatus()
    }

    private fun takePhoto() {
        val ic = imageCapture ?: return
        val loc = best
        if (loc == null || System.currentTimeMillis() - loc.time > 60000) {
            toast("Todavía no hay posición GPS reciente. Esperá unos segundos."); return
        }
        val name = "EDEA_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
        val file = File(photoDir, name)
        ic.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(),
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(r: ImageCapture.OutputFileResults) {
                    try {
                        val e = ExifInterface(file)
                        e.setGpsInfo(loc)
                        e.setAttribute(ExifInterface.TAG_USER_COMMENT,
                            "EdeaCamera GPS +-%.0f m (%s)".format(loc.accuracy, loc.provider))
                        e.saveAttributes()
                        copyToGallery(file)
                        toast("Foto guardada con coordenadas")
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
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/EdeaCamera")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return
        contentResolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } }
    }

    private fun shareFiles() {
        val files = todayFiles()
        if (files.isEmpty()) { toast("No hay fotos de hoy"); return }
        send(files, "application/octet-stream")
    }

    private fun shareZip() {
        val files = todayFiles()
        if (files.isEmpty()) { toast("No hay fotos de hoy"); return }
        val zip = File(cacheDir, "relevamiento_" +
            SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) + ".zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            files.forEach { f ->
                z.putNextEntry(ZipEntry(f.name))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
        send(listOf(zip), "application/zip")
    }

    private fun send(files: List<File>, mime: String) {
        val uris = ArrayList(files.map {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", it) })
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
