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
    private val foodPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) { selectedFoodUri=uri; toast("Image selected") } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)
        // Render the home screen first. Camera widgets are created only inside the live-session screen.
        ui()
    }

    private var sessionActive = false
    private var sessionStart = 0L
    private val sessionLog = mutableListOf<String>()
    private var selectedFoodUri: Uri? = null
    private var useFrontCamera = true
    private var previousMouthY: Float? = null
    private var previousEyesClosed = false
    private var blinkCount = 0
    private var lastMetricLog = 0L
    private var lastMouthMovementAt = 0L
    private var mouthMovementSignals = 0
    private fun ui() { showHome() }
    private fun page(title: String, subtitle: String = ""): LinearLayout {
        val root = LinearLayout(this).apply { orientation=1; setPadding(18,18,18,24); setBackgroundColor(0xFF10251B.toInt()) }
        root.addView(TextView(this).apply { text=title; textSize=24f; setTextColor(-1); setPadding(2,8,2,8) })
        if (subtitle.isNotBlank()) root.addView(TextView(this).apply { text=subtitle; textSize=13f; setTextColor(0xFFD0DDD4.toInt()) })
        return root
    }
    private fun btn(s:String, f:()->Unit)=Button(this).apply { text=s; setOnClickListener { f() } }
    private fun txt(s:String,size:Float=15f)=TextView(this).apply { text=s; textSize=size; setTextColor(-1); setPadding(2,8,2,8) }
    private fun field(h:String,multi:Boolean=false)=EditText(this).apply { hint=h; setTextColor(-1); setHintTextColor(0xFFB8C9BE.toInt()); if(multi) minLines=3 }
    private fun display(root:LinearLayout) { val s=ScrollView(this); s.addView(root); setContentView(s) }
    private fun showWeeklyDashboard() {
        val r=page("Weekly wellness dashboard","A simple summary of records you chose to save in the last 7 days. This is not a medical assessment.")
        val cutoff = java.util.Calendar.getInstance().apply { add(java.util.Calendar.DAY_OF_YEAR, -6) }.time
        val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val mealLines = (prefs.getString("entries", "") ?: "").lines().filter { it.isNotBlank() && it.length >= 10 && it.substring(0,10).matches(Regex("\\d{4}-\\d{2}-\\d{2}")) && try { !dayFormat.parse(it.substring(0,10))!!.before(cutoff) } catch (_:Exception) { false } }
        val moodLines = (prefs.getString("mood_history", "") ?: "").lines().filter { it.contains("Mood (") && it.length >= 10 && try { !dayFormat.parse(it.substring(0,10))!!.before(cutoff) } catch (_:Exception) { false } }
        val hydrationLines = (prefs.getString("hydration_history", "") ?: "").lines().filter { it.isNotBlank() && it.length >= 10 && try { !dayFormat.parse(it.substring(0,10))!!.before(cutoff) } catch (_:Exception) { false } }
        val reports = prefs.getString("session_reports", "") ?: ""
        val sessionDates = Regex("Eating session — (\\d{4}-\\d{2}-\\d{2})").findAll(reports).map { it.groupValues[1] }.filter { try { !dayFormat.parse(it)!!.before(cutoff) } catch (_:Exception) { false } }.toList()
        val durationMinutes = Regex("Duration: (\\d+) min").findAll(reports).map { it.groupValues[1].toIntOrNull() ?: 0 }.toList()
        r.addView(txt("LAST 7 DAYS",18f))
        r.addView(txt("Meal / food journal check-ins: ${mealLines.size}"))
        r.addView(txt("Self-reported mood check-ins: ${moodLines.size}"))
        r.addView(txt("Hydration check-ins: ${hydrationLines.size}"))
        r.addView(txt("Completed sessions: ${sessionDates.size}"))
        r.addView(txt("Recorded session time (all saved reports): ${durationMinutes.sum()} minutes"))
        r.addView(txt("MOOD CHECK-IN SUMMARY",18f))
        if (moodLines.isEmpty()) r.addView(txt("No mood check-ins recorded in the last 7 days."))
        else moodLines.groupBy { line -> line.substringAfter("Mood (").substringBefore("):") }.forEach { (stage, rows) -> r.addView(txt("$stage: ${rows.size}")) }
        r.addView(txt("This dashboard counts entries only. It cannot determine whether a meal was healthy, whether you drank enough water, or infer emotions from camera signals.",13f))
        r.addView(btn("LOG A HYDRATION CHECK-IN") { showHydrationCheckIn() })
        r.addView(btn("SHARE WEEKLY SUMMARY") { shareText("Weekly wellness summary", "Last 7 days\\nMeal check-ins: ${mealLines.size}\\nMood check-ins: ${moodLines.size}\\nHydration check-ins: ${hydrationLines.size}\\nCompleted sessions: ${sessionDates.size}\\nRecorded session time: ${durationMinutes.sum()} minutes") })
        r.addView(btn("HOME") { showHome() }); display(r)
    }
    private fun showHydrationCheckIn() {
        val choices = arrayOf("Water — 1 glass", "Water — 2 glasses", "Other drink", "I am thirsty (not logged as a drink)")
        android.app.AlertDialog.Builder(this).setTitle("Hydration check-in")
            .setMessage("Record what you choose to report. This does not measure your hydration status.")
            .setItems(choices) { dialog, which ->
                val entry = timeStamp() + " — " + choices[which]
                val old = prefs.getString("hydration_history", "") ?: ""
                prefs.edit().putString("hydration_history", (entry + "\\n" + old).take(12000)).apply()
                toast("Hydration check-in saved"); dialog.dismiss()
            }.setNegativeButton("CANCEL", null).show()
    }

    private fun showPrivacy() {
        val r=page("Privacy & your data","Your journal, mood check-ins and session reports are stored in this app's local preferences. Sharing is always initiated by you.")
        r.addView(txt("Camera: the live-session screen requests camera access for on-device face signals. Leave that screen or revoke camera permission in Android settings to stop/disable access. Camera signals are not a diagnosis or a reliable mood assessment.",14f))
        r.addView(btn("EXPORT MY WELLNESS DATA") {
            val backup = "AI WELLNESS COACH — LOCAL DATA EXPORT\nExported: " + timeStamp() +
                "\n\nMEAL JOURNAL\n" + (prefs.getString("entries", "") ?: "") +
                "\n\nMOOD HISTORY\n" + (prefs.getString("mood_history", "") ?: "") +
                "\n\nSESSION REPORTS\n" + (prefs.getString("session_reports", "") ?: "")
            shareText("Wellness data export", backup)
        })
        r.addView(btn("DELETE JOURNAL, MOOD HISTORY & SESSION REPORTS") {
            android.app.AlertDialog.Builder(this)
                .setTitle("Delete personal wellness records?")
                .setMessage("This permanently clears locally saved meal entries, mood check-ins and session reports from this app. Provider settings and API keys are not changed.")
                .setNegativeButton("CANCEL", null)
                .setPositiveButton("DELETE") { _, _ ->
                    prefs.edit().remove("entries").remove("mood_history").remove("session_reports").remove("hydration_history").remove("eating_habit_history").remove("latest_eating_habit").apply()
                    toast("Local wellness records deleted")
                    showPrivacy()
                }.show()
        })
        r.addView(btn("HOME") { showHome() })
        display(r)
    }

    private fun showHome() {
        val r=page("AI Wellness & Eating Coach","Supportive tools, not diagnosis or medical advice.")
        r.addView(btn("WEEKLY WELLNESS DASHBOARD") { showWeeklyDashboard() }); r.addView(btn(if (prefs.getBoolean("offline_only", true)) "PROCESSING: OFFLINE ONLY" else "PROCESSING: ONLINE AI ENABLED") { val next=!prefs.getBoolean("offline_only",true); prefs.edit().putBoolean("offline_only",next).apply(); toast(if(next) "Offline-only mode enabled" else "Online AI enabled; provider charges may apply"); showHome() }); r.addView(btn("START LIVE SESSION") { showSession() }); r.addView(btn("FOOD PHOTO: CAMERA OR FILE") { showFood() })
        r.addView(btn("AI PROVIDERS & KEY VERIFICATION") { showProviders() }); r.addView(btn("AI / OFFLINE COACH") { showCoach() }); r.addView(btn("SESSION REPORTS") { showReports() })
        r.addView(btn("MEAL JOURNAL") { showJournal() }); r.addView(btn("PRIVACY, EXPORT & DELETE DATA") { showPrivacy() }); r.addView(btn("INSPECT FILE / APK") { picker.launch(arrayOf("*/*")) })
        r.addView(btn("ANALYZE GITHUB REPOSITORY") { showRepo() })
        r.addView(txt("Important: face/eye detection cannot reliably identify chewing, swallowing, food or mistakes. This build does not yet provide validated automatic eating-action recognition.",13f))
        display(r)
    }
    private fun showSession() {
        val r=page("Live eating session","Camera preview with spoken prompts. Stop any time.")
        preview=PreviewView(this).apply { layoutParams=LinearLayout.LayoutParams(-1,0,1f); minimumHeight=440; scaleType=PreviewView.ScaleType.FILL_CENTER }; r.addView(preview)
        status=txt("Camera starting…"); r.addView(status); response=txt("Session not started."); r.addView(response)
        meal=field("Optional: what are you eating/drinking and approximate portion?",true); r.addView(meal)
        r.addView(btn("SWITCH CAMERA: "+if(useFrontCamera) "FRONT → REAR" else "REAR → FRONT") { useFrontCamera=!useFrontCamera; startCamera() })
        r.addView(btn("ANALYZE SESSION — OFFLINE / OPTIONAL ONLINE") { analyzeLiveSession() })
        r.addView(btn("MOOD CHECK-IN — BEFORE EATING") { showMoodCheckIn("before eating") })
        r.addView(btn("EATING HABIT CHECK-IN — PACE & AWARENESS") { showEatingHabitCheckIn() })
        r.addView(btn("MOOD CHECK-IN — AFTER / DURING EATING") { showMoodCheckIn(if (sessionActive) "during eating" else "after eating") })
        r.addView(btn("LOOK UP FOOD IN FREE DATABASE") { lookupFreeFood() })
        r.addView(btn("TOGGLE SPOKEN COACHING") { voice=!voice; toast(if(voice) "Voice enabled" else "Voice disabled"); if(voice) speak("Voice coach enabled. I will offer gentle reminders, not claim to detect eating actions.") })
        r.addView(btn("COACH ME NOW — SPEAK A TIP") { val tip=nextSessionTip(); response.text=tip; if(voice) speak(tip) else toast("Enable spoken coaching first"); if(sessionActive) sessionLog.add(timeStamp()+" — Manual coach tip: "+tip) })
        r.addView(btn(if(sessionActive) "END SESSION AND SAVE REPORT" else "START SESSION") { if(sessionActive) finishSession() else beginSession() })
        r.addView(btn("HOME") { showHome() }); display(r)
        if(ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED) startCamera() else permission.launch(Manifest.permission.CAMERA)
    }
    private fun showMoodCheckIn(stage: String = if (sessionActive) "during eating" else "general check-in") {
        val moods = arrayOf("Calm / comfortable", "Happy / content", "Stressed / anxious", "Sad / low", "Frustrated / overwhelmed", "Tired / low energy", "Hungry", "Very hungry", "Satisfied / comfortably full", "Uncomfortably full", "Nauseated / unwell", "Other / prefer not to say")
        android.app.AlertDialog.Builder(this)
            .setTitle("How are you feeling — $stage?")
            .setMessage("Your self-report is the source of truth. Camera expressions cannot reliably tell your mood or feelings.")
            .setSingleChoiceItems(moods, -1) { dialog, which ->
                val selected = moods[which]
                val note = timeStamp() + " — Mood ($stage): " + selected
                if (sessionActive) sessionLog.add(note)
                val history = prefs.getString("mood_history", "") ?: ""
                prefs.edit().putString("mood_history", (note + "\n" + history).take(20000)).apply()
                response.text = "You reported: $selected. " + when (selected) {
                    "Stressed / anxious", "Frustrated / overwhelmed" -> "Try one slow comfortable breath and take your time. Skip this if breathing exercises feel uncomfortable."
                    "Very hungry" -> "Consider whether you are ready for a satisfying meal or snack; no need to rush."
                    "Satisfied / comfortably full" -> "You can pause or stop eating if that feels right for you."
                    "Uncomfortably full", "Nauseated / unwell" -> "Pause eating and attend to your comfort. Seek medical advice for severe, persistent, or concerning symptoms."
                    "Tired / low energy" -> "Consider a rest and water if you are thirsty."
                    else -> "Thanks for checking in. There is no right or wrong feeling to report."
                }
                if (voice) speak(response.text.toString())
                toast("Mood check-in saved" + if (sessionActive) " to this session" else "")
                dialog.dismiss()
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    private fun showEatingHabitCheckIn() {
        val choices = arrayOf(
            "Comfortable pace — feels right",
            "I feel rushed / eating quickly",
            "I am distracted while eating",
            "I tend to take large bites",
            "I pause and notice hunger/fullness",
            "I am unsure / prefer not to say"
        )
        android.app.AlertDialog.Builder(this)
            .setTitle("Eating habits — your check-in")
            .setMessage("Choose what best describes your experience. This is self-reported, not camera detection.")
            .setSingleChoiceItems(choices, -1) { dialog, which ->
                val selected = choices[which]
                val note = timeStamp() + " — Eating habit: " + selected
                if (sessionActive) sessionLog.add(note)
                val old = prefs.getString("eating_habit_history", "") ?: ""
                prefs.edit().putString("eating_habit_history", (note + "\\n" + old).take(16000)).putString("latest_eating_habit", selected).apply()
                val advice = when (which) {
                    1 -> "If it feels helpful, pause briefly between bites. There is no target speed to meet."
                    2 -> "If you want, reduce distractions for a few minutes and notice the meal at your own pace."
                    3 -> "Try a comfortable bite size that feels easy to manage. No need to force a change."
                    4 -> "Keep using the hunger and fullness cues that work for you."
                    else -> "Thanks for checking in. Your comfort and preferences matter."
                }
                response.text = "Saved: $selected\\n$advice"
                if (voice) speak(advice)
                toast("Eating habit check-in saved")
                dialog.dismiss()
            }.setNegativeButton("CANCEL", null).show()
    }

    private fun beginSession() { sessionStart=System.currentTimeMillis(); sessionActive=true; sessionLog.clear(); blinkCount=0; previousEyesClosed=false; previousMouthY=null; lastMetricLog=0L; lastMouthMovementAt=0L; mouthMovementSignals=0; sessionLog.add(timeStamp()+" — Session started"); response.text="Session active. On-device signals are estimates only; eating/drinking/chewing are not classified."; if(voice) speak("Your session has started. Take comfortable bites, chew at your own pace, and pause when you want."); showSession() }
    private fun finishSession() {
        sessionActive=false; val end=System.currentTimeMillis(); val seconds=((end-sessionStart)/1000).coerceAtLeast(0)
        val faceRecords=sessionLog.count { it.contains("Face metrics") }
        val moodRecords=sessionLog.filter { it.contains("Mood (") }
        val foodNotes=try { meal.text.toString().trim() } catch (_:Exception) { "" }
        val report="Eating session — "+SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.getDefault()).format(Date(sessionStart))+"\nStarted: "+SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.getDefault()).format(Date(sessionStart))+"\nEnded: "+timeStamp()+"\nDuration: "+(seconds/60)+" min "+(seconds%60)+" sec\nFood / portion notes: "+foodNotes.ifBlank { "Not provided" }+"\nCamera metric log entries: "+faceRecords+" (signals only, not mood or eating-action recognition)\nSelf-reported mood check-ins: "+moodRecords.size+"\n"+moodRecords.joinToString("\n")+"\n\nSESSION LOG\n"+sessionLog.joinToString("\n")+"\n\nLimitations: no validated eating-action, food-image, emotion, or mistake detection was performed unless a separately identified model/API was explicitly used."
        val old=prefs.getString("session_reports","") ?: ""; prefs.edit().putString("session_reports",report+"\n\n----------------\n\n"+old).apply(); if(voice) speak("Session ended. The report is saved on this device."); showReports()
    }
    private fun showFood() {
        val r=page("Food photo & nutrition","Image estimates are approximate and may require a paid API.")
        meal=field("Optional food, drink, portion or ingredients",true); r.addView(meal)
        response=txt("Choose or capture a food photo, then tap analyze."); r.addView(response)
        r.addView(btn("TAKE FOOD PHOTO") { openFoodCamera() }); r.addView(btn("CHOOSE IMAGE FILE") { foodPicker.launch(arrayOf("image/*")) })
        r.addView(btn("ANALYZE SELECTED FOOD PHOTO (ONLINE)") { val u=selectedFoodUri; if(u==null) toast("Take or select a photo first") else analyzeFoodPhoto(u) })
        r.addView(btn("ANALYZE FOOD TEXT OFFLINE") { response.text=offlineFoodAnalysis(meal.text.toString().trim()) })
        r.addView(txt("Offline analysis uses the food description you type; it cannot identify the photo without an image model.",13f))
        r.addView(btn("HOME") { showHome() }); display(r)
    }
    private fun openFoodCamera() { try { startActivityForResult(Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE),8041) } catch(e:Exception) { toast("Camera app unavailable; choose an image file.") } }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) { super.onActivityResult(requestCode,resultCode,data); if(requestCode==8041 && resultCode==RESULT_OK) { val b=data?.extras?.get("data") as? Bitmap; if(b!=null) { val f=File(cacheDir,"food_capture.jpg"); f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG,88,it) }; selectedFoodUri=Uri.fromFile(f); toast("Photo captured. Tap analyze.") } } }
    private fun showProviders() {
        val r=page("AI provider manager","Offline-only processing is the default. Enable online AI on the home screen only when you choose to send data to a provider.")
        provider=Spinner(this).apply { adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,listOf("OpenAI","Google Gemini","Anthropic Claude")); setSelection(prefs.getInt("provider",0).coerceIn(0,2)) }; r.addView(provider)
        key=field("API key for selected provider"); key.setText(prefs.getString("key_"+provider.selectedItemPosition,"") ?: ""); r.addView(key)
        provider.onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener { override fun onNothingSelected(p:android.widget.AdapterView<*>?) {} ; override fun onItemSelected(p:android.widget.AdapterView<*>?,v:android.view.View?,pos:Int,id:Long) { key.setText(prefs.getString("key_"+pos,"") ?: "") } }
        r.addView(btn("SAVE PROVIDER KEY") { prefs.edit().putString("key_"+provider.selectedItemPosition,key.text.toString().trim()).putInt("provider",provider.selectedItemPosition).apply(); toast("Saved on device") })
        r.addView(btn("VERIFY KEY WITH TEST REQUEST") { verifyProvider() })
        r.addView(txt("Current mode: "+if(prefs.getBoolean("offline_only",true)) "OFFLINE ONLY — no AI provider requests" else "ONLINE AI ENABLED — provider charges and data transfer may apply",13f))
        r.addView(txt("The offline coach is currently a local rule-based coach, not a bundled generative language model. Food-photo classification is not yet available offline.",13f))
        r.addView(btn("OPEN OPENAI BILLING") { open("https://platform.openai.com/settings/organization/billing/overview") }); r.addView(btn("OPEN GEMINI API KEYS") { open("https://aistudio.google.com/app/apikey") }); r.addView(btn("OPEN ANTHROPIC CONSOLE") { open("https://console.anthropic.com/") }); r.addView(btn("HOME") { showHome() }); display(r)
    }
    private fun verifyProvider() { val ch=provider.selectedItemPosition; val k=key.text.toString().trim(); if(k.isBlank()) { toast("Enter a key"); return }; prefs.edit().putString("key_"+ch,k).putInt("provider",ch).apply(); val r=page("API verification","Testing the selected provider…"); response=txt("Testing…"); r.addView(response); r.addView(btn("BACK TO PROVIDERS") { showProviders() }); display(r); worker.execute { try { val ans=callProvider(ch,k,"Reply with exactly: API key test successful."); runOnUiThread { response.text="CONNECTED\n"+ans } } catch(e:Exception) { runOnUiThread { response.text="FAILED\n"+(e.message ?: "Unknown error")+"\nCheck key, model access, quota, billing and internet." } } } }
    private fun callProvider(ch:Int,k:String,p:String):String=when(ch) { 1->gemini(k,p); 2->claude(k,p); else->openai(k,p) }
    private fun showCoach() {
        val r=page("AI / Offline coach","Uses configured APIs when available; otherwise gives simple offline guidance.")
        meal=field("Describe your meal, drink, pace or question",true); r.addView(meal)
        response=txt("Your response will appear here.",15f); r.addView(response)
        r.addView(btn("ASK COACH (ONLINE WITH OFFLINE FALLBACK)") { askAI() })
        r.addView(btn("OFFLINE AGENT ONLY — NO API / NO INTERNET") { val note=meal.text.toString().trim(); response.text=offlineCoach(note); if(voice) speak(response.text.toString()) })
        r.addView(btn("HOME") { showHome() })
        display(r)
    }

    private fun analyzeLiveSession() {
        val duration=if(sessionStart>0) ((System.currentTimeMillis()-sessionStart).coerceAtLeast(0)/60000L) else 0L
        val observations=sessionLog.takeLast(20).joinToString("\n").ifBlank { "No session observations recorded yet." }
        val food=try { meal.text.toString().trim() } catch (_:Exception) { "" }
        val prompt="Analyze this wellness session supportively. Separate observed facts from unknowns. Do not claim to detect bites, chewing, swallowing, drinking, food portions, mood, or eating errors from face signals. Give a summary, limitations, two gentle suggestions, and questions to improve accuracy. Do not diagnose or prescribe. Duration minutes: "+duration+"; food/portion notes: "+food.ifBlank { "Not provided" }+"; on-device log:\n"+observations
        response.text="Analyzing session…"
        val local=offlineSessionAnalysis(food,duration,observations)
        worker.execute {
            var result=""
            var lastError:Exception?=null
            val preferred=prefs.getInt("provider",0).coerceIn(0,2)
            if (!prefs.getBoolean("offline_only", true)) for(candidate in listOf(preferred,(preferred+1)%3,(preferred+2)%3)) {
                val k=prefs.getString("key_"+candidate,"") ?: ""
                if(k.isBlank()) continue
                try { result=callProvider(candidate,k,prompt); break } catch(e:Exception) { lastError=e }
            }
            if(result.isBlank()) result=local+if(prefs.getBoolean("offline_only",true)) "\n\nOffline-only mode is enabled. No network request was made." else "\n\nOnline AI unavailable: "+(lastError?.message ?: "No API keys saved.")+"\nOffline analysis used; no paid service required."
            runOnUiThread { response.text=result; if(voice) speak(result) }
            if(sessionActive) sessionLog.add(timeStamp()+" — Session analysis completed (AI or offline fallback).")
        }
    }

    private fun offlineSessionAnalysis(food:String,duration:Long,observations:String):String {
        val blink=Regex("estimated blink count=(\\d+)").findAll(observations).mapNotNull { it.groupValues.getOrNull(1)?.toIntOrNull() }.lastOrNull()
        return "SESSION ANALYTICS — OFFLINE\n\nDuration so far: "+duration+" minutes.\n\nFood/portion notes: "+food.ifBlank { "Not provided; add your own notes for better feedback." }+"\n\nFace observation records: "+sessionLog.count { it.contains("Face metrics") }+"\n\nLast logged blink estimate: "+(blink?.toString() ?: "not available")+"\n\nCamera limits: face/eye/head signals are not reliable indicators of eating speed, chewing, swallowing, hydration, mood or correctness.\n\nGentle suggestions: sit comfortably upright; take comfortable bites and allow time to chew and swallow before the next bite; pause occasionally to check hunger and fullness; drink according to thirst and personal needs.\n\nFor more useful analytics, add meal, portion, hunger before/after, fullness, drinks and concerns in your own words."
    }

    private fun lookupFreeFood() {
        val query=try { meal.text.toString().trim() } catch (_:Exception) { "" }
        if(query.isBlank()) { toast("Enter a food name or product first"); return }
        response.text="Searching Open Food Facts (free public food database)…"
        worker.execute {
            try {
                val url="https://world.openfoodfacts.org/cgi/search.pl?action=process&search_terms="+java.net.URLEncoder.encode(query,"UTF-8")+"&search_simple=1&json=1&page_size=5"
                val c=URL(url).openConnection() as HttpURLConnection
                c.connectTimeout=12000; c.readTimeout=15000
                c.setRequestProperty("User-Agent","AIWellnessEatingCoach/1.0 (Android app)")
                val raw=(if(c.responseCode in 200..299) c.inputStream else c.errorStream).bufferedReader().use { it.readText() }
                if(c.responseCode !in 200..299) throw Exception("Database HTTP "+c.responseCode)
                val products=JSONObject(raw).optJSONArray("products") ?: JSONArray()
                val out=StringBuilder("OPEN FOOD FACTS — PUBLIC DATABASE\nSearch: "+query+"\nValues depend on product labels and serving basis; verify the package.\n\n")
                var shown=0
                for(i in 0 until products.length()) {
                    val p=products.optJSONObject(i) ?: continue
                    val name=p.optString("product_name").ifBlank { p.optString("generic_name") }
                    if(name.isBlank()) continue
                    val nutr=p.optJSONObject("nutriments") ?: JSONObject()
                    out.append("• ").append(name).append("\n")
                    val brand=p.optString("brands"); if(brand.isNotBlank()) out.append("Brand: ").append(brand).append("\n")
                    out.append("Per 100 g (when provided): energy ").append(nutr.opt("energy-kcal_100g") ?: "n/a").append(" kcal; protein ").append(nutr.opt("proteins_100g") ?: "n/a").append(" g; carbs ").append(nutr.opt("carbohydrates_100g") ?: "n/a").append(" g; fat ").append(nutr.opt("fat_100g") ?: "n/a").append(" g; fiber ").append(nutr.opt("fiber_100g") ?: "n/a").append(" g\n\n")
                    shown++; if(shown>=5) break
                }
                if(shown==0) out.append("No matching products found. Try a shorter name or use offline food analysis.")
                runOnUiThread { response.text=out.toString(); if(voice) speak("Food database search complete. Please verify product and serving details.") }
            } catch(e:Exception) { runOnUiThread { response.text="Free food database lookup failed: "+(e.message ?: "network error")+". Check internet, or use offline food analysis." } }
        }
    }

    private fun nextSessionTip():String {
        val habit = prefs.getString("latest_eating_habit", "") ?: ""
        val adaptive = when {
            habit.contains("rushed") -> "You previously reported feeling rushed. If useful, try a comfortable pause between bites. There is no required eating speed."
            habit.contains("distracted") -> "You previously mentioned distractions. Would a short, screen-free moment help you focus on the meal?"
            habit.contains("large bites") -> "You previously reported taking large bites. Choose a bite size that feels comfortable and easy to manage."
            habit.contains("hunger/fullness") -> "You previously said you notice hunger and fullness. Check in with those cues again, without judging yourself."
            else -> ""
        }
        if (adaptive.isNotBlank()) return adaptive
        val tips=listOf(
            "Take your time. Try a comfortable bite, chew as feels natural, and swallow before taking the next bite.",
            "Pause for a moment and notice whether you are still hungry, comfortably satisfied, or would like a drink.",
            "Sit in a comfortable, upright position while eating. If you cough, choke, or have trouble swallowing, stop eating and seek appropriate help.",
            "There is no perfect pace. Put your utensil down for a moment if that feels helpful; avoid forcing yourself to eat more or less.",
            "Take a gentle breath and check how you feel. The camera cannot verify bites, chewing, swallowing, food, or emotions."
        )
        val idx=((System.currentTimeMillis()/60000L)%tips.size).toInt()
        return tips[idx]
    }

    private fun showReports() {
        val r=page("Session reports","Reports saved locally on this phone.")
        r.addView(txt(prefs.getString("session_reports","")?.ifBlank { "No completed sessions yet." } ?: "No completed sessions yet."))
        r.addView(btn("SHARE REPORT") { shareText("Wellness session reports",prefs.getString("session_reports","No reports yet.") ?: "No reports yet.") })
        r.addView(btn("HOME") { showHome() }); display(r)
    }
    private fun showJournal() {
        val r=page("Meal journal","Entries are stored locally on this phone.")
        meal=field("Describe meal, portion, drinks, hunger/fullness or goal",true); r.addView(meal)
        r.addView(btn("SAVE CHECK-IN") { saveMeal() })
        r.addView(btn("ANALYZE JOURNAL OFFLINE") { val report=offlineJournalAnalysis(); Toast.makeText(this, "Journal analysis ready below", Toast.LENGTH_SHORT).show(); journal.text=report })
        r.addView(btn("VIEW MOOD & FEELINGS HISTORY") { journal.text = prefs.getString("mood_history", "")?.ifBlank { "No mood check-ins yet. Use the mood check-in buttons during a session." } ?: "No mood check-ins yet." })
        r.addView(btn("SHARE JOURNAL") { shareText("Wellness meal journal",prefs.getString("entries","No entries yet.") ?: "No entries yet.") })
        journal=txt(prefs.getString("entries","")?.ifBlank { "No entries yet." } ?: "No entries yet."); r.addView(journal)
        r.addView(btn("HOME") { showHome() }); display(r)
    }
    private fun shareText(title:String,body:String) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,body),"Share " + title))
    }
    private data class FoodInfo(val kcal:Int,val protein:Int,val carbs:Int,val fat:Int,val fibre:Int,val serving:String)
    private val foodTable by lazy { mapOf(
        "rice" to FoodInfo(205,4,45,0,1,"1 cup cooked"), "roti" to FoodInfo(120,3,20,3,3,"1 medium roti"),
        "chapati" to FoodInfo(120,3,20,3,3,"1 medium chapati"), "idli" to FoodInfo(60,2,12,0,1,"1 medium idli"),
        "dosa" to FoodInfo(170,4,25,6,2,"1 medium plain dosa"), "oats" to FoodInfo(150,5,27,3,4,"1 cup cooked"),
        "egg" to FoodInfo(78,6,1,5,0,"1 large egg"), "banana" to FoodInfo(105,1,27,0,3,"1 medium banana"),
        "apple" to FoodInfo(95,0,25,0,4,"1 medium apple"), "milk" to FoodInfo(122,8,12,5,0,"1 cup whole milk"),
        "curd" to FoodInfo(100,6,8,4,0,"1 cup plain curd"), "yogurt" to FoodInfo(100,6,8,4,0,"1 cup plain yogurt"),
        "dal" to FoodInfo(180,12,30,2,8,"1 cup cooked dal"), "lentil" to FoodInfo(180,12,30,2,8,"1 cup cooked lentils"),
        "chicken" to FoodInfo(230,35,0,9,0,"100 g cooked chicken"), "paneer" to FoodInfo(265,18,6,20,0,"100 g paneer"),
        "tofu" to FoodInfo(145,16,4,9,2,"100 g tofu"), "salad" to FoodInfo(50,2,10,0,4,"1 bowl salad"),
        "bread" to FoodInfo(80,3,15,1,1,"1 slice bread"), "potato" to FoodInfo(160,4,37,0,4,"1 medium potato"),
        "almond" to FoodInfo(164,6,6,14,4,"28 g almonds"), "nuts" to FoodInfo(170,5,6,15,3,"28 g mixed nuts"),
        "orange" to FoodInfo(62,1,15,0,3,"1 medium orange"), "juice" to FoodInfo(110,2,26,0,0,"1 cup juice"),
        "coffee" to FoodInfo(5,0,0,0,0,"1 cup black coffee"), "tea" to FoodInfo(2,0,0,0,0,"1 cup plain tea")
    ) }
    private fun offlineFoodAnalysis(note:String):String {
        if(note.isBlank()) return "Type the food and approximate portion first. Example: 2 idli, 1 cup sambar, tea with milk."
        val n=note.lowercase(Locale.getDefault())
        val matches=foodTable.filterKeys { key -> Regex("\\b"+Regex.escape(key)+"\\b").containsMatchIn(n) }
        if(matches.isEmpty()) return "OFFLINE FOOD CHECK\nI couldn't match a food in my small built-in reference list. Try common foods and portions. Include cooking method, oil/ghee, sauces and drink additions. This is not photo recognition."
        val lines=matches.map { (name,info) -> "• " + name + " — approx " + info.kcal + " kcal; protein " + info.protein + " g, carbs " + info.carbs + " g, fat " + info.fat + " g, fibre " + info.fibre + " g per " + info.serving }
        val kcal=matches.values.sumOf { it.kcal }; val protein=matches.values.sumOf { it.protein }; val carbs=matches.values.sumOf { it.carbs }; val fat=matches.values.sumOf { it.fat }; val fibre=matches.values.sumOf { it.fibre }
        return "OFFLINE FOOD ESTIMATE (rough reference servings)\nInput: " + note + "\n\n" + lines.joinToString("\n") + "\n\nIf you had one reference serving of each matched item: about " + kcal + " kcal, protein " + protein + " g, carbs " + carbs + " g, fat " + fat + " g, fibre " + fibre + " g.\n\nCounts are not inferred from your text. Mixed dishes, oil, brands and portions change results. Treat this as a rough guide, not a precise nutrition measurement."
    }
    private fun offlineJournalAnalysis():String {
        val raw=prefs.getString("entries","") ?: ""
        if(raw.isBlank()) return "No journal entries yet. Save meal check-ins first."
        val entries=raw.lines().filter { it.isNotBlank() }
        fun count(pattern:String)=entries.count { it.contains(Regex(pattern,RegexOption.IGNORE_CASE)) }
        val water=count("water|hydration")
        val fruit=count("fruit|apple|banana|orange|berries")
        val veg=count("vegetable|veggie|salad|spinach|broccoli")
        val protein=count("egg|chicken|fish|dal|lentil|bean|tofu|paneer|yogurt|curd")
        val pace=count("fast|rush|quick|slow|chew|pace")
        return "OFFLINE JOURNAL SUMMARY\nSaved entries: " + entries.size + "\nEntries mentioning water/hydration: " + water + "\nEntries mentioning fruit: " + fruit + "\nEntries mentioning vegetables: " + veg + "\nEntries mentioning protein foods: " + protein + "\nEntries mentioning eating pace: " + pace + "\n\nThese are keyword counts, not a nutritional assessment.\n\nRecent entries:\n" + entries.takeLast(5).joinToString("\n")
    }
    private fun timeStamp()=SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.getDefault()).format(Date())
    private fun saveMeal() {
        val entry=SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.getDefault()).format(Date())+" — "+meal.text.toString().trim().ifBlank { "Meal / snack check-in" }
        val old=prefs.getString("entries","") ?: ""
        prefs.edit().putString("entries", if(old.isBlank()) entry else "$old\n$entry").apply()
        refreshJournal(); toast("Saved locally")
    }
    private fun refreshJournal() { journal.text=prefs.getString("entries","")?.ifBlank { "No entries yet." } ?: "No entries yet." }
    private fun offlineCoach(note: String): String {
        val n=note.trim().lowercase(Locale.getDefault())
        val tips=mutableListOf<String>()
        tips.add("LOCAL OFFLINE WELLNESS AGENT")
        tips.add("Mode: on-device rules and guidance. No API key, internet, or paid service is used.")
        when {
            n.isBlank() || n in listOf("hi","hello","hey","start") ->
                tips.add("Hi. I can help you check in with pace, hydration, hunger/fullness, balanced meals, and your session observations. Try asking: “I'm eating too fast”, “I'm thirsty”, or “I feel full”.")
            listOf("water","drink","thirst","hydration","sip").any { n.contains(it) } ->
                tips.add("Hydration check: sit comfortably and take small, unhurried sips according to your needs. Do not force fluids. Stop and seek appropriate help if drinking causes repeated coughing, choking, or difficulty swallowing.")
            listOf("fast","quick","rush","speed","chew","chewing","bite").any { n.contains(it) } ->
                tips.add("Pace check: try one comfortable bite at a time, put the utensil down between bites, and allow yourself time before the next bite. This app cannot confirm chewing from the camera.")
            listOf("full","enough","stop","satisfied","stuffed").any { n.contains(it) } ->
                tips.add("Fullness check: pausing or stopping when comfortably satisfied is okay. You do not have to finish food just because it is on the plate.")
            listOf("hungry","snack","meal","food","eat","eating").any { n.contains(it) } ->
                tips.add("Meal check: choose food that satisfies you and fits your preferences. When practical, combine sources of energy with protein, fruit/vegetables, and fibre. One meal does not need to be perfect.")
            listOf("calorie","calories","weight","diet","lose weight").any { n.contains(it) } ->
                tips.add("Nutrition note: a camera cannot measure calories accurately. Portion size, cooking oil, sauces, and hidden ingredients can change estimates substantially. Avoid extreme restriction; seek a registered dietitian for personal advice.")
            listOf("mood","sad","angry","happy","emotion","stress","anxious").any { n.contains(it) } ->
                tips.add("I can't determine your mood or mental state from facial appearance. If useful, describe how you feel in your own words; try a slow breath and a brief, judgment-free check-in.")
            listOf("photo","picture","what is this","identify").any { n.contains(it) } ->
                tips.add("This offline mode has no bundled image-recognition model, so it cannot identify food in a photo. Describe the food and approximate portion for general guidance.")
            listOf("camera","detect","chew","swallow","drinking","recognition","recognize").any { n.contains(it) } ->
                tips.add("Current on-device vision estimates face presence, eye-open probability, approximate blink count, smile signal, head angles, and a rough mouth-area movement proxy. These are not validated eating-action detections; this build cannot reliably recognize bites, chewing, swallowing, or drinking.")
            else ->
                tips.add("Try a simple check-in: What are you eating or drinking? How hungry or comfortably full do you feel? Would a pause, a drink, or a slower pace help? I can offer general guidance, but I cannot diagnose or replace a clinician.")
        }
        tips.add("Safety and limits: this is a small offline rule-based assistant packaged in the APK, not a generative language model. It does not infer emotion, diagnose conditions, or automatically know what you ate.")
        return tips.joinToString("\n\n")
    }
    private fun askAI() {
        val note=try { meal.text.toString().trim() } catch (_:Exception) { "" }
        val prompt="Act as a kind, nonjudgmental general wellness and eating-habit coach. Do not diagnose or prescribe. Avoid shame, extreme diets, calorie obsession, or inferring hunger/emotions from facial appearance. Encourage balanced nourishment and professional help when appropriate. User check-in: "+note.ifBlank { "Give a gentle general wellness check-in." }
        if (prefs.getBoolean("offline_only", true)) { response.text=offlineCoach(note)+"\n\nOffline-only mode is enabled. No network request was made."; if(voice) speak(response.text.toString()); return }
        response.text="Trying configured providers…"
        worker.execute {
            var result=""
            var lastError:Exception?=null
            val preferred=prefs.getInt("provider",0).coerceIn(0,2)
            for (candidate in listOf(preferred,(preferred+1)%3,(preferred+2)%3)) {
                val saved=prefs.getString("key_"+candidate,"") ?: ""
                if(saved.isBlank()) continue
                try { result=callProvider(candidate,saved,prompt); prefs.edit().putInt("provider",candidate).apply(); break }
                catch(e:Exception) { lastError=e }
            }
            if(result.isBlank()) result=offlineCoach(note)+"\n\nOnline providers unavailable: "+(lastError?.message ?: "No API keys saved.")
            runOnUiThread { response.text=result; if(voice) speak(result) }
        }
    }
    private fun shareContent() {
        val text=buildString {
            val m=meal.text.toString().trim()
            if(m.isNotBlank()) append("My wellness/meal check-in: $m\n\n")
            append(response.text.toString().take(5000))
        }.trim()
        val intent=Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,text)
        startActivity(Intent.createChooser(intent,"Share wellness note"))
    }

    private fun analyzeFoodPhoto(uri:Uri) {
        if (prefs.getBoolean("offline_only", true)) { response.text="OFFLINE FOOD PHOTO MODE\n\nThis build does not yet include a bundled, validated food-image classification model. Your photo stays on this device; describe the food in the text field for offline guidance, or enable online AI if you explicitly want remote image analysis."; return }
        val choice=prefs.getInt("provider",0).coerceIn(0,2)
        val configuredKey=prefs.getString("key_"+choice,"") ?: ""
        if(configuredKey.isBlank()) { toast("Save a provider API key in AI Provider Manager first"); return }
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
                var result=""
                var lastError:Exception?=null
                for(candidate in listOf(choice,(choice+1)%3,(choice+2)%3)) {
                    val k=prefs.getString("key_"+candidate,"") ?: ""
                    if(k.isBlank()) continue
                    try {
                        result=when(candidate) { 1 -> geminiImage(k,prompt,encoded); 2 -> claudeImage(k,prompt,encoded); else -> openaiImage(k,prompt,encoded) }
                        prefs.edit().putInt("provider",candidate).apply()
                        break
                    } catch(e:Exception) { lastError=e }
                }
                if(result.isBlank()) result="Offline mode cannot identify food in a photo. Please describe the food manually.\n\n"+offlineCoach(note)+"\n\nProvider errors: "+(lastError?.message ?: "No working configured provider.")
                runOnUiThread { response.text=result; try { meal.setText(if(note.isBlank()) "Photo estimate: "+result.take(500) else note+"\nPhoto estimate: "+result.take(500)) } catch (_:Exception) {}; toast("Analysis finished; verify any nutrition estimates") }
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
        val url="https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent?key="+java.net.URLEncoder.encode(k,"UTF-8")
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
        val url="https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent?key="+java.net.URLEncoder.encode(k,"UTF-8")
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
                                append("Package: ${info.packageName}\nVersion: ${info.versionName ?: "unknown"}\n")
                                append("Requested permissions: ${(info.requestedPermissions ?: emptyArray()).joinToString { it }}\n")
                            } else append("Package metadata unavailable (APK may be invalid or use an unsupported format).\n")
                            ZipFile(temp).use { zip ->
                                val entries=zip.entries(); var count=0; var dex=0; var native=0; var manifest=false
                                while(entries.hasMoreElements() && count<5000) { val e=entries.nextElement(); count++; if(e.name.endsWith(".dex")) dex++; if(e.name.startsWith("lib/") && e.name.endsWith(".so")) native++; if(e.name=="AndroidManifest.xml") manifest=true }
                                append("ZIP entries inspected: $count\nDEX files: $dex\nNative libraries: $native\nManifest present: $manifest\n")
                            }
                        } catch(_:Exception) { append("Could not read APK structure.\n") } finally { temp.delete() }
                        append("Static checks only. This does not decompile code, detect all malware, or certify an APK as safe.\n")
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

    private fun showRepo() {
        val r=page("GitHub repository analysis","Reads public repository metadata; a token may be needed for private repositories.")
        repoInput=field("Repository, for example owner/repository"); r.addView(repoInput)
        githubToken=field("Optional GitHub token (read-only; never share it)",true); r.addView(githubToken)
        response=txt("Repository summary will appear here."); r.addView(response)
        r.addView(btn("ANALYZE REPOSITORY") { analyzeRepo() })
        r.addView(btn("HOME") { showHome() }); display(r)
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
                val selector=if(useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                cam.unbindAll(); cam.bindToLifecycle(this,selector,p,analysis)
                status.text="Camera active • "+(if(useFrontCamera) "front camera" else "rear camera")+" • on-device observation"
            } catch(e:Exception) { status.text="Camera unavailable: ${e.message}" }
        },ContextCompat.getMainExecutor(this))
    }
    private fun observe(faces:List<Face>) {
        val f=faces.maxByOrNull { it.boundingBox.width()*it.boundingBox.height() }
        if(f==null) {
            status.text="No face detected. Adjust camera position and lighting."
            previousMouthY=null
            previousEyesClosed=false
            return
        }
        val now=System.currentTimeMillis()
        val left=f.leftEyeOpenProbability
        val right=f.rightEyeOpenProbability
        val eyeText="${left?.let { (it*100).toInt() } ?: "—"}% / ${right?.let { (it*100).toInt() } ?: "—"}%"
        val closed=(left!=null && right!=null && left<0.25f && right<0.25f)
        if(previousEyesClosed && !closed) blinkCount++
        previousEyesClosed=closed
        val smile=f.smilingProbability
        val smileText=smile?.let { if(it>=0.70f) "higher smile signal" else if(it>=0.35f) "some smile signal" else "low smile signal" } ?: "smile estimate unavailable"
        val yaw=f.headEulerAngleY.toInt()
        val roll=f.headEulerAngleZ.toInt()
        var mouthText="mouth movement unavailable"
        val landmark=f.getLandmark(FaceLandmark.MOUTH_BOTTOM)
        if(landmark!=null) {
            val normalizedY=(landmark.position.y-f.boundingBox.top).toFloat()/f.boundingBox.height().coerceAtLeast(1)
            val previous=previousMouthY
            if(previous!=null && kotlin.math.abs(normalizedY-previous)>0.012f && now-lastMouthMovementAt>700L) { lastMouthMovementAt=now; mouthMovementSignals++ }
            previousMouthY=normalizedY
            mouthText=if(now-lastMouthMovementAt<1500L) "mouth-area movement signal" else "no clear mouth-area movement signal"
        } else previousMouthY=null
        status.text="Face: detected\nEyes open (L/R): $eyeText • estimated blinks: $blinkCount\nVisible expression signal: $smileText (cannot determine mood/feelings)\nHead angle: yaw ${yaw}°, roll ${roll}°\nMouth-area movement signal count: $mouthMovementSignals (unvalidated proxy, not chewing detection)\nEating/drinking/swallowing: NOT detected by this build."
        if(sessionActive && now-lastMetricLog>15000L) {
            lastMetricLog=now
            val event="${timeStamp()} — Face metrics: eyes L/R=$eyeText; estimated blink count=$blinkCount; smile signal=${smile?.let { (it*100).toInt().toString()+"%" } ?: "unavailable"}; head yaw=${yaw}°, roll=${roll}°; mouth-area movement signal count=$mouthMovementSignals (not chewing detection)."
            sessionLog.add(event)
        }
        if(sessionActive && voice && now-lastSpeech>90000L) {
            lastSpeech=now
            val tip=nextSessionTip()
            speak(tip)
            sessionLog.add(timeStamp()+" — Spoken coach reminder: "+tip)
        }
    }
    private fun speak(s:String) { if(ttsReady && voice && s.isNotBlank()) tts.speak(s.take(1000),TextToSpeech.QUEUE_FLUSH,null,"coach") }
    override fun onInit(s:Int) { ttsReady=s==TextToSpeech.SUCCESS; if(ttsReady) tts.language=Locale.getDefault() }
    private fun toast(s:String) = Toast.makeText(this,s,Toast.LENGTH_LONG).show()
    private fun open(url:String) { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))) }
    override fun onDestroy() { super.onDestroy(); worker.shutdown(); if(::tts.isInitialized) { tts.stop(); tts.shutdown() } }
}
