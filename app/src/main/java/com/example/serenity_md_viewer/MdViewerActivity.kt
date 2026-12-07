package com.example.serenity_md_viewer

import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.webkit.WebView
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.example.serenitydroid.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader

class MdViewerActivity : AppCompatActivity() {

    private val openDocumentLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { loadUri(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_md_viewer)

        val webView = findViewById<WebView>(R.id.webView)
        webView.settings.javaScriptEnabled = true

        findViewById<ImageButton>(R.id.btnBack).setOnClickListener {
            finish()
        }

        findViewById<Button>(R.id.btnOpenFile).setOnClickListener {
            openDocumentLauncher.launch(arrayOf("text/*", "application/pdf", "*/*"))
        }

        intent?.data?.let { uri ->
            loadUri(uri)
        } ?: run {
            val demoText = "# Serenity MD & PDF Viewer\n\n- Quick access\n- Optimized view for Markdown and PDF\n- **Part of Serenity Core**"
            loadMarkdownText(demoText)
        }
    }

    private fun loadUri(uri: Uri) {
        val fileName = resolveFileName(uri)
        val mimeType = contentResolver.getType(uri) ?: ""
        findViewById<TextView>(R.id.tvTitle).text = fileName.uppercase()

        if (mimeType == "application/pdf" || fileName.endsWith(".pdf", ignoreCase = true)) {
            loadPdfUri(uri)
        } else {
            CoroutineScope(Dispatchers.IO).launch {
                val text = runCatching {
                    contentResolver.openInputStream(uri)?.use { stream ->
                        BufferedReader(InputStreamReader(stream)).readText()
                    }
                }.getOrNull() ?: "# Error reading file\n\nUnable to open document."

                withContext(Dispatchers.Main) {
                    loadMarkdownText(text)
                }
            }
        }
    }

    private fun loadPdfUri(uri: Uri) {
        CoroutineScope(Dispatchers.IO).launch {
            val html = renderPdfToHtml(uri)
            withContext(Dispatchers.Main) {
                val webView = findViewById<WebView>(R.id.webView)
                webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
            }
        }
    }

    private fun renderPdfToHtml(uri: Uri): String {
        return try {
            val pfd = contentResolver.openFileDescriptor(uri, "r") ?: return "<p style='color:#FF4D4D;'>Error opening PDF file.</p>"
            val pdfRenderer = android.graphics.pdf.PdfRenderer(pfd)
            val pageCount = pdfRenderer.pageCount
            val htmlBuilder = java.lang.StringBuilder()
            htmlBuilder.append("""
                <!DOCTYPE html>
                <html>
                <head>
                    <meta name="viewport" content="width=device-width, initial-scale=1.0">
                    <style>
                        body { font-family: sans-serif; padding: 12px; background: #0D0D12; color: #FFFFFF; text-align: center; margin: 0; }
                        .pdf-page { max-width: 100%; border-radius: 8px; margin-bottom: 16px; box-shadow: 0 4px 12px rgba(0,0,0,0.6); }
                        .page-label { color: #00FF96; font-size: 13px; margin-bottom: 6px; font-weight: bold; font-family: monospace; }
                        .header-title { color: #00FF96; margin-bottom: 16px; text-align: left; border-bottom: 1px solid #333; padding-bottom: 8px; font-family: monospace; }
                    </style>
                </head>
                <body>
                    <div class="header-title">PDF Document ($pageCount Page${if (pageCount > 1) "s" else ""})</div>
            """.trimIndent())

            for (i in 0 until pageCount) {
                val page = pdfRenderer.openPage(i)
                val width = page.width * 2
                val height = page.height * 2
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bitmap)
                canvas.drawColor(android.graphics.Color.WHITE)
                page.render(bitmap, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                page.close()

                val baos = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.PNG, 80, baos)
                val base64 = android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
                bitmap.recycle()

                htmlBuilder.append("""
                    <div>
                        <div class="page-label">Page ${i + 1} of $pageCount</div>
                        <img class="pdf-page" src="data:image/png;base64,$base64" />
                    </div>
                """.trimIndent())
            }
            pdfRenderer.close()
            pfd.close()
            htmlBuilder.append("</body></html>")
            htmlBuilder.toString()
        } catch (e: Exception) {
            "<p style='color:#FF4D4D;'>Failed to render PDF: ${e.message}</p>"
        }
    }

    private fun loadMarkdownText(mdText: String) {
        val html = """
            <!DOCTYPE html>
            <html>
            <head>
                <meta name="viewport" content="width=device-width, initial-scale=1.0">
                <script src="https://cdn.jsdelivr.net/npm/marked/marked.min.js"></script>
                <style>
                    body { font-family: sans-serif; padding: 20px; background: #0D0D12; color: #FFFFFF; line-height: 1.6; }
                    code { background: #1A1A24; padding: 2px 6px; border-radius: 4px; color: #00FF96; }
                    pre { background: #1A1A24; padding: 12px; border-radius: 6px; overflow-x: auto; border: 1px solid #333; }
                    blockquote { border-left: 4px solid #00FF96; margin-left: 0; padding-left: 12px; color: #B0B0B0; }
                    a { color: #00FF96; }
                    h1, h2, h3 { color: #00FF96; border-bottom: 1px solid #333; padding-bottom: 8px; }
                </style>
            </head>
            <body>
                <div id="content"></div>
                <script>
                    const rawMd = ${JSONObject.quote(mdText)};
                    document.getElementById('content').innerHTML = marked.parse(rawMd);
                </script>
            </body>
            </html>
        """.trimIndent()

        val webView = findViewById<WebView>(R.id.webView)
        webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
    }

    private fun resolveFileName(uri: Uri): String {
        var name = "Document"
        try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1 && cursor.moveToFirst()) {
                    val resolved = cursor.getString(nameIndex)
                    if (!resolved.isNullOrBlank()) name = resolved
                }
            }
        } catch (_: Exception) {}
        if (name == "Document") {
            val lastSegment = uri.lastPathSegment ?: ""
            val clean = lastSegment.substringAfterLast("/").substringAfterLast(":")
            if (clean.isNotBlank()) name = clean
        }
        return name
    }
}
