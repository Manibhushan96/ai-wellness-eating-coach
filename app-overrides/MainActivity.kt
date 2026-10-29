package com.manibhushan.wellnesscoach

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.speech.tts.TextToSpeech
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipFile

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {
    private val prefs by lazy { getSharedPreferences("coach", MODE_PRIVATE) }
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var preview: PreviewView
    private lateinit var status: TextView
    private lateinit var response: TextView
    private lateinit var journal: TextView
    private lateinit var provider: Spinner
    private lateinit var key: EditText
    private lateinit var meal: EditText
    private lateinit var repoInput: EditText
    private lateinit var githubToken: EditText
    private lateinit var tts: TextToSpeech
    private var voice = false
    private var ttsReady = false
    private var lastSpeech = 0L

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) startCamera() else status.text = "Camera disabled; other features remain available." }
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) inspect(uri) }
    private val foodPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) analyzeFoodPhoto(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)
        ui()
        refreshJournal()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera() else permission.launch(Manifest.permission.CAMERA)
    }

    private fun ui() {
        val root = LinearLayout(this).apply { orientation = 1; setPadding(18, 18, 18, 24); setBackgroundColor(0xFF10251B.toInt()) }
        fun label(s: String, size: Float = 15f) = TextView(this).apply { text=s; textSize=size; setTextColor(0xFFFFFFFF.toInt()); setPadding(2, 8, 2, 8) }
        fun button(s: String, f: () -> Unit) = Button(this).apply { text=s; setOnClickListener { f() } }
        fun field(h: String, multi: Boolean = false) = EditText(this).apply { hint=h; setTextColor(-1); setHintTextColor(0xFFB8C9BE.toInt()); setPadding(12,10,12,10); if(multi) minLines=3 }
        root.addView(label("AI Wellness & Eating Coach", 24f))
        root.addView(label("Supportive tools, not diagnosis or medical advice.", 13f))
        preview = PreviewView(this).apply { layoutParams=LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 260); scaleType=PreviewView.ScaleType.FILL_CENTER }
        root.addView(preview)
        status=label("Starting camera…"); root.addView(status)
        root.addView(button("Toggle spoken prompts") { voice=!voice; toast(if(voice) "Voice enabled" else "Voice disabled"); if(voice) speak("Take a gentle pause and check in with what you need.") })
        root.addView(label("AI provider",20f))
        provider=Spinner(this).apply { adapter=ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("OpenAI","Google Gemini","Anthropic Claude")); setSelection(prefs.getInt("provider",0).coerceIn(0,2)) }
        root.addView(provider)
        key=field("Provider API key (stored on this phone)"); key.setText(prefs.getString("key","") ?: ""); root.addView(key)
        root.addView(label("API use may incur charges. Keys stay in app preferences; do not share your phone. For production, use a secure backend.",12f))
        root.addView(label("Meal / check-in",20f))
        meal=field("Describe food, drink, hunger, mood or goal (optional)",true); root.addView(meal)
        root.addView(button("Save meal / check-in") { saveMeal() })
        root.addView(button("Choose food photo and estimate nutrition") { foodPicker.launch(arrayOf("image/*")) })
        root.addView(label("Photo analysis uses your selected AI provider and API key. Portion sizes and nutrition are approximate; verify important dietary information.",12f))
        root.addView(button("Ask AI coach") { askAI() })
        root.addView(button("Share meal or AI response") { shareContent() })
        root.addView(button("Speak response") { speak(response.text.toString()) })
        root.addView(label("AI response",20f))
        response=label("Enter an API key to enable provider-powered coaching."); root.addView(response)
        root.addView(label("Inspect a file",20f))
        root.addView(label("Choose source/text files for basic keyword checks or an APK for metadata inspection. This is not a full security audit or decompiler.",12f))
        root.addView(button("Choose file to inspect") { picker.launch(arrayOf("*/*")) })
        root.addView(label("Local meal journal",20f))
        journal=label(""); root.addView(journal)
        root.addView(label("Official integrations",20f))
        root.addView(label("GitHub/social services require their own OAuth/API approval. This app does not collect social passwords or pretend to connect accounts.",12f))
        root.addView(button("Open this GitHub project") { open("https://github.com/Manibhushan96/ai-wellness-eating-coach") })
        root.addView(label("Analyze a GitHub repository",18f))
        repoInput=field("Repository owner/name, e.g. octocat/Hello-World"); repoInput.setText("Manibhushan96/ai-wellness-eating-coach"); root.addView(repoInput)
        githubToken=field("Optional GitHub fine-grained token for private repos"); root.addView(githubToken)
        root.addView(button("Analyze repository metadata and file tree") { analyzeRepo() })
        root.addView(button("Open OpenAI API keys") { open("https://platform.openai.com/api-keys") })
        root.addView(button("Open Gemini API keys") { open("https://aistudio.google.com/app/apikey") })
        root.addView(button("Open Anthropic console") { open("https://console.anthropic.com/") })
        val scroll=ScrollView(this); scroll.addView(root); setContentView(scroll)
    }

    private fun saveMeal() {
        val entry=SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.getDefault()).format(Date())+" — "+meal.text.toString().trim().ifBlank { "Meal / snack check-in" }
        val old=prefs.getString("entries","") ?: ""
        prefs.edit().putString("entries", if(old.isBlank()) entry else "$old\n$entry").apply()
        refreshJournal(); toast("Saved locally")
    }
    private fun refreshJournal() { journal.text=prefs.getString("entries","")?.ifBlank { "No entries yet." } ?: "No entries yet." }
    private fun askAI() {
        val apiKey=key.text.toString().trim()
        if(apiKey.isBlank()) { toast("Add your API key first"); return }
        val choice=provider.selectedItemPosition
        prefs.edit().putString("key",apiKey).putInt("provider",choice).apply()
        val prompt="Act as a kind, nonjudgmental general wellness and eating-habit coach. Do not diagnose or prescribe. Avoid shame, extreme diets, calorie obsession, or inferring hunger/emotions from facial appearance. Encourage balanced nourishment and professional help when appropriate. User check-in: "+meal.text.toString().ifBlank { "Give a gentle general wellness check-in." }
        response.text="Thinking…"
        worker.execute {
            try {
                val result=when(choice) { 1 -> gemini(apiKey,prompt); 2 -> claude(apiKey,prompt); else -> openai(apiKey,prompt) }
                runOnUiThread { response.text=result; if(voice) speak(result) }
            } catch(e:Exception) { runOnUiThread { response.text="Request failed: ${e.message ?: "network error"}. Check API key, internet and billing." } }
        }
    }
    private fun shareContent() {
        val text=buildString {
            val m=meal.text.toString().trim()
            if(m.isNotBlank()) append("My wellness/meal check-in: $m\\n\\n")
            append(response.text.toString().take(5000))
        }.trim()
        val intent=Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,text)
        startActivity(Intent.createChooser(intent,"Share wellness note"))
    }

    private fun analyzeFoodPhoto(uri:Uri) {
        val apiKey=key.text.toString().trim()
        if(apiKey.isBlank()) { toast("Add your selected AI provider API key first"); return }
        val choice=provider.selectedItemPosition
        prefs.edit().putString("key",apiKey).putInt("provider",choice).apply()
        response.text="Preparing food photo…"
        worker.execute {
            try {
                val original=contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: throw Exception("Could not read image")
                val scale=minOf(1.0,1200.0/maxOf(original.width,original.height))
                val bitmap=if(scale<1.0) Bitmap.createScaledBitmap(original,(original.width*scale).toInt().coerceAtLeast(1),(original.height*scale).toInt().coerceAtLeast(1),true) else original
                val out=ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG,78,out)
                if(bitmap!==original) bitmap.recycle()
                original.recycle()
                val encoded=Base64.encodeToString(out.toByteArray(),Base64.NO_WRAP)
                val note=meal.text.toString().trim()
                val prompt="Estimate the food and drinks visible in this photo. Be cautious: identify likely items, state assumptions about portion size, give a broad estimated calorie range and approximate protein/carbohydrate/fat ranges only when reasonable, note uncertainty and hidden ingredients, and suggest one balanced, non-restrictive improvement. Do not diagnose or infer health conditions. User notes: "+note.ifBlank { "No extra details." }+". Format clearly and say this is not a precise measurement."
                val result=when(choice) { 1 -> geminiImage(apiKey,prompt,encoded); 2 -> claudeImage(apiKey,prompt,encoded); else -> openaiImage(apiKey,prompt,encoded) }
                runOnUiThread { response.text=result; meal.setText(if(note.isBlank()) "Photo estimate: "+result.take(500) else note+"\\nPhoto estimate: "+result.take(500)); toast("Photo estimate ready; values are approximate") }
            } catch(e:Exception) { runOnUiThread { response.text="Food photo analysis failed: ${e.message ?: "unknown error"}. Check API key, provider access, internet and billing." } }
        }
    }

    private fun openaiImage(k:String,p:String,image:String):String {
        val content=JSONArray()
            .put(JSONObject().put("type","text").put("text",p))
            .put(JSONObject().put("type","image_url").put("image_url",JSONObject().put("url","data:image/jpeg;base64,"+image).put("detail","low")))
        val b=JSONObject().put("model","gpt-4o-mini").put("messages",JSONArray().put(JSONObject().put("role","user").put("content",content)))
        return request("https://api.openai.com/v1/chat/completions",b,mapOf("Authorization" to "Bearer $k")).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
    }
    private fun geminiImage(k:String,p:String,image:String):String {
        val parts=JSONArray()
            .put(JSONObject().put("text",p))
            .put(JSONObject().put("inline_data",JSONObject().put("mime_type","image/jpeg").put("data",image)))
        val b=JSONObject().put("contents",JSONArray().put(JSONObject().put("parts",parts)))
        val url="https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key="+java.net.URLEncoder.encode(k,"UTF-8")
        return request(url,b,emptyMap()).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
    }
    private fun claudeImage(k:String,p:String,image:String):String {
        val content=JSONArray()
            .put(JSONObject().put("type","text").put("text",p))
            .put(JSONObject().put("type","image").put("source",JSONObject().put("type","base64").put("media_type","image/jpeg").put("data",image)))
        val b=JSONObject().put("model","claude-3-5-haiku-latest").put("max_tokens",900).put("messages",JSONArray().put(JSONObject().put("role","user").put("content",content)))
        return request("https://api.anthropic.com/v1/messages",b,mapOf("x-api-key" to k,"anthropic-version" to "2023-06-01")).getJSONArray("content").getJSONObject(0).getString("text")
    }

    private fun request(url:String, body:JSONObject, headers:Map<String,String>):JSONObject {
        val c=URL(url).openConnection() as HttpURLConnection
        c.requestMethod="POST"; c.connectTimeout=20000; c.readTimeout=45000; c.doOutput=true
        c.setRequestProperty("Content-Type","application/json")
        headers.forEach { (k,v)->c.setRequestProperty(k,v) }
        c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val stream=if(c.responseCode in 200..299) c.inputStream else c.errorStream
        val raw=stream.bufferedReader().use { it.readText() }
        if(c.responseCode !in 200..299) throw Exception("HTTP ${c.responseCode}: ${raw.take(250)}")
        return JSONObject(raw)
    }
    private fun openai(k:String,p:String):String {
        val b=JSONObject().put("model","gpt-4o-mini").put("messages",JSONArray().put(JSONObject().put("role","user").put("content",p)))
        return request("https://api.openai.com/v1/chat/completions",b,mapOf("Authorization" to "Bearer $k")).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
    }
    private fun gemini(k:String,p:String):String {
        val b=JSONObject().put("contents",JSONArray().put(JSONObject().put("parts",JSONArray().put(JSONObject().put("text",p)))))
        val url="https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key="+java.net.URLEncoder.encode(k,"UTF-8")
        return request(url,b,emptyMap()).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
    }
    private fun claude(k:String,p:String):String {
        val b=JSONObject().put("model","claude-3-5-haiku-latest").put("max_tokens",700).put("messages",JSONArray().put(JSONObject().put("role","user").put("content",p)))
        return request("https://api.anthropic.com/v1/messages",b,mapOf("x-api-key" to k,"anthropic-version" to "2023-06-01")).getJSONArray("content").getJSONObject(0).getString("text")
    }

    private fun inspect(uri:Uri) {
        response.text="Inspecting file…"
        worker.execute {
            try {
                var name="selected-file"
                contentResolver.query(uri,null,null,null,null)?.use { c -> val i=c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME); if(c.moveToFirst()&&i>=0) name=c.getString(i) ?: name }
                val mime=contentResolver.getType(uri) ?: "unknown"
                val size=contentResolver.openAssetFileDescriptor(uri,"r")?.use { it.length } ?: -1
                val textFile=name.endsWith(".kt",true)||name.endsWith(".java",true)||name.endsWith(".xml",true)||name.endsWith(".json",true)||name.endsWith(".md",true)||name.endsWith(".txt",true)||name.endsWith(".gradle",true)
                val text=if(textFile) contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText().take(10000) } ?: "" else ""
                val report=buildString {
                    append("Basic file inspection\nName: $name\nMIME: $mime\nSize: ${if(size>=0) "$size bytes" else "unknown"}\n")
                    if(name.endsWith(".apk",true)) {
                        append("\nAPK inspection (static, best-effort)\n")
                        val temp=File(cacheDir,"inspection.apk")
                        contentResolver.openInputStream(uri)?.use { input -> temp.outputStream().use { output -> input.copyTo(output) } }
                        try {
                            val info=packageManager.getPackageArchiveInfo(temp.absolutePath,PackageManager.GET_PERMISSIONS)
                            if(info!=null) {
                                append("Package: ${info.packageName}\\nVersion: ${info.versionName ?: "unknown"}\\n")
                                append("Requested permissions: ${(info.requestedPermissions ?: emptyArray()).joinToString { it }}\\n")
                            } else append("Package metadata unavailable (APK may be invalid or use an unsupported format).\\n")
                            ZipFile(temp).use { zip ->
                                val entries=zip.entries(); var count=0; var dex=0; var native=0; var manifest=false
                                while(entries.hasMoreElements() && count<5000) { val e=entries.nextElement(); count++; if(e.name.endsWith(".dex")) dex++; if(e.name.startsWith("lib/") && e.name.endsWith(".so")) native++; if(e.name=="AndroidManifest.xml") manifest=true }
                                append("ZIP entries inspected: $count\\nDEX files: $dex\\nNative libraries: $native\\nManifest present: $manifest\\n")
                            }
                        } catch(_:Exception) { append("Could not read APK structure.\\n") } finally { temp.delete() }
                        append("Static checks only. This does not decompile code, detect all malware, or certify an APK as safe.\\n")
                    }
                    if(text.isNotBlank()) {
                        append("\nText preview:\n"); append(text.take(3500))
                        val checks=listOf("Possible key/token keyword" to Regex("(?i)(api[_-]?key|secret|token)"),"Cleartext HTTP URL" to Regex("http://"),"Android permission" to Regex("android.permission."))
                        append("\n\nKeyword checks: "+checks.filter { it.second.containsMatchIn(text) }.joinToString { it.first }.ifBlank { "No matches found" })
                    } else if(!name.endsWith(".apk",true)) append("\nBinary or unsupported file; no deep analysis performed.")
                }
                runOnUiThread { response.text=report }
            } catch(e:Exception) { runOnUiThread { response.text="Inspection failed: ${e.message}" } }
        }
    }


    private fun analyzeRepo() {
        val repo=repoInput.text.toString().trim()
        if(!repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) { toast("Enter owner/repository"); return }
        val token=githubToken.text.toString().trim()
        response.text="Checking GitHub repository…"
        worker.execute {
            try {
                fun get(path:String):JSONObject {
                    val c=URL("https://api.github.com/repos/"+repo+path).openConnection() as HttpURLConnection
                    c.connectTimeout=15000; c.readTimeout=20000
                    c.setRequestProperty("Accept","application/vnd.github+json")
                    c.setRequestProperty("X-GitHub-Api-Version","2022-11-28")
                    if(token.isNotBlank()) c.setRequestProperty("Authorization","Bearer "+token)
                    val stream=if(c.responseCode in 200..299) c.inputStream else c.errorStream
                    val raw=stream.bufferedReader().use { it.readText() }
                    if(c.responseCode !in 200..299) throw Exception("GitHub HTTP ${c.responseCode}: ${raw.take(180)}")
                    return JSONObject(raw)
                }
                val meta=get("")
                val branch=meta.optString("default_branch","main")
                val tree=get("/git/trees/"+java.net.URLEncoder.encode(branch,"UTF-8")+"?recursive=1")
                val entries=tree.optJSONArray("tree") ?: JSONArray()
                val files=mutableListOf<String>()
                var kotlin=0; var java=0; var xml=0; var workflow=0; var gradle=0
                for(i in 0 until entries.length()) {
                    val e=entries.optJSONObject(i) ?: continue
                    val path=e.optString("path")
                    if(e.optString("type")=="blob") {
                        files.add(path)
                        if(path.endsWith(".kt")) kotlin++
                        if(path.endsWith(".java")) java++
                        if(path.endsWith(".xml")) xml++
                        if(path.startsWith(".github/workflows/")) workflow++
                        if(path.endsWith(".gradle") || path.endsWith(".gradle.kts")) gradle++
                    }
                }
                val report="GitHub repository report\nName: ${meta.optString("full_name")}\nDescription: ${meta.optString("description","(none)")}\nDefault branch: $branch\nStars: ${meta.optInt("stargazers_count")} • Forks: ${meta.optInt("forks_count")} • Open issues: ${meta.optInt("open_issues_count")}\nFiles in tree: ${files.size}\nKotlin: $kotlin • Java: $java • XML: $xml • Gradle files: $gradle • Workflows: $workflow\n\nFirst files:\n"+files.take(80).joinToString("\n")
                runOnUiThread { response.text=report }
            } catch(e:Exception) { runOnUiThread { response.text="Repository analysis failed: ${e.message}. Private repositories need a token with read-only Contents/Metadata access." } }
        }
    }

    private fun startCamera() {
        val future=ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val cam=future.get()
                val p=Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
                val opts=FaceDetectorOptions.Builder().setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST).setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL).setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL).build()
                val detector=FaceDetection.getClient(opts)
                val analysis=ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis.setAnalyzer(worker) { proxy ->
                    val image=proxy.image
                    if(image==null) proxy.close() else detector.process(InputImage.fromMediaImage(image,proxy.imageInfo.rotationDegrees))
                        .addOnSuccessListener { faces->runOnUiThread { observe(faces) } }
                        .addOnFailureListener { runOnUiThread { status.text="On-device observation unavailable." } }
                        .addOnCompleteListener { proxy.close() }
                }
                cam.unbindAll(); cam.bindToLifecycle(this,CameraSelector.DEFAULT_FRONT_CAMERA,p,analysis)
                status.text="Camera active • on-device observation"
            } catch(e:Exception) { status.text="Camera unavailable: ${e.message}" }
        },ContextCompat.getMainExecutor(this))
    }
    private fun observe(faces:List<Face>) {
        val f=faces.maxByOrNull { it.boundingBox.width()*it.boundingBox.height() }
        if(f==null) { status.text="No face detected. Camera is optional."; return }
        val l=f.leftEyeOpenProbability; val r=f.rightEyeOpenProbability
        status.text="Face detected • eye-open estimates ${l?.let { (it*100).toInt() } ?: "—"}% / ${r?.let { (it*100).toInt() } ?: "—"}%. This cannot infer eating or emotion."
        if(voice && System.currentTimeMillis()-lastSpeech>90000L) { lastSpeech=System.currentTimeMillis(); speak("Take a gentle pause and check in with what your body needs.") }
    }
    private fun speak(s:String) { if(ttsReady && voice && s.isNotBlank()) tts.speak(s.take(1000),TextToSpeech.QUEUE_FLUSH,null,"coach") }
    override fun onInit(s:Int) { ttsReady=s==TextToSpeech.SUCCESS; if(ttsReady) tts.language=Locale.getDefault() }
    private fun toast(s:String) = Toast.makeText(this,s,Toast.LENGTH_LONG).show()
    private fun open(url:String) { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))) }
    override fun onDestroy() { super.onDestroy(); worker.shutdown(); if(::tts.isInitialized) { tts.stop(); tts.shutdown() } }
}
